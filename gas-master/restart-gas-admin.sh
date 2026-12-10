#!/usr/bin/env bash
# 将本脚本与 gas-admin.jar 放在同一目录，用启动该服务的账号执行。
set -eo pipefail
umask 027

die() { printf '错误：%s\n' "$*" >&2; exit 1; }
follow_logs=0
(( $# <= 1 )) || die "用法：bash restart-gas-admin.sh [--follow|--no-follow]"
case "${1:-}" in
    '') if [[ -t 1 ]]; then follow_logs=1; fi ;;
    --follow) follow_logs=1 ;;
    --no-follow) ;;
    *) die "用法：bash restart-gas-admin.sh [--follow|--no-follow]" ;;
esac
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
app_dir=$(pwd -P)
java=/opt/jdk-17/bin/java
pid_file="$app_dir/gas-admin.pid"
bind_address=${SERVER_ADDRESS:-127.0.0.1}
probe_host=$bind_address
log_dir=${GAS_LOG_DIR:-/usr/local/rsx/logs/gas}
export GAS_LOG_DIR="$log_dir"
log_file="$log_dir/gas-admin.log"
export SPRING_CONFIG_ADDITIONAL_LOCATION=${SPRING_CONFIG_ADDITIONAL_LOCATION:-optional:file:/etc/gas/prod.private.properties}

[[ $(uname -s) == Linux ]] || die "请在 Linux 服务器上执行。"
for tool in flock readlink ss awk nohup setsid systemd-cat curl; do
    command -v "$tool" >/dev/null || die "缺少命令 $tool"
done
if (( follow_logs )); then command -v tail >/dev/null || die "缺少命令 tail"; fi
case "$bind_address" in
    0.0.0.0) probe_host=127.0.0.1 ;;
    127.0.0.1) ;;
    *)
        [[ $bind_address =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || die "SERVER_ADDRESS 应填写 IPv4 地址。"
        command -v ip >/dev/null || die "需要 ip 命令核对本机网卡地址。"
        ip -4 -o addr show | awk -v wanted="$bind_address" '
            { split($4, addr, "/"); if (addr[1] == wanted) found=1 }
            END { exit !found }' || die "SERVER_ADDRESS 应填写本机网卡上的 IPv4，可用 ip -4 addr show 查看。"
        ;;
esac
probe_url="http://$probe_host:9090/internal/h5-ready"
[[ -r gas-admin.jar && -f gas-admin.jar ]] || die "找不到 $app_dir/gas-admin.jar"
jar=$(readlink -f -- gas-admin.jar)
[[ -x $java ]] || die "找不到 $java"
version=$("$java" -version 2>&1) || die "无法运行 $java"
[[ $version == *'version "17.'* || $version == *'version "17"'* ]] || die "$java 的版本应为 17"

exec 9>"$app_dir/.gas-admin.restart.lock"
flock -n 9 || die "已有重启操作正在进行。"
"/opt/jdk-17/bin/jar" tf "$jar" | awk '$0 == "BOOT-INF/classes/com/gas/GasApplication.class" {found=1} END {exit !found}' \
    || die "无法读取 gas-admin 启动类，请检查 JAR。"
mkdir -p -- "$log_dir"
[[ -w $log_dir && ( ! -e $log_file || -w $log_file ) ]] || die "日志目录或文件不可写：$log_file"
systemd-cat -t gas-admin true || die "无法连接系统日志。"

# 兼容手动启动时传给 -jar 的绝对路径和相对路径。PID 文件只供查询。
matches_jar() {
    local pid=$1 exe arg path cwd
    exe=$(readlink "/proc/$pid/exe" 2>/dev/null) || return 1
    [[ ${exe##*/} == java || ${exe##*/} == 'java (deleted)' ]] || return 1
    {
        IFS= read -r -d '' arg || return 1
        while IFS= read -r -d '' arg; do
            case "$arg" in
                -jar)
                    IFS= read -r -d '' path || return 1
                    if [[ $path != /* ]]; then
                        cwd=$(readlink "/proc/$pid/cwd") || return 1
                        path="$cwd/$path"
                    fi
                    [[ $(readlink -f -- "$path") == "$jar" ]]
                    return ;;
                -cp|-classpath|--class-path|-p|--module-path|--add-opens|--add-exports|--add-reads)
                    IFS= read -r -d '' arg || return 1 ;;
                -*) ;;
                *) return 1 ;;
            esac
        done
        return 1
    } 2>/dev/null < "/proc/$pid/cmdline"
}

running_pid() {
    local proc
    for proc in /proc/[0-9]*; do
        if matches_jar "${proc##*/}"; then printf '%s\n' "${proc##*/}"; fi
    done
}

listeners() { ss -ltnp 'sport = :9090' | awk '$1 == "LISTEN"'; }
old_pid=$(running_pid)
[[ $old_pid != *$'\n'* ]] || die "发现多个本项目实例，请先核对进程。"
sockets=$(listeners)
while IFS= read -r socket; do
    [[ -z $socket || ( -n $old_pid && $socket == *"pid=$old_pid,"* ) ]] \
        || die "9090 由其他进程占用或无法核实归属，请检查 ss -ltnp。"
done <<< "$sockets"

if [[ -n $old_pid ]] && matches_jar "$old_pid"; then
    printf '正在停止 gas-admin（PID %s）…\n' "$old_pid"
    kill -TERM "$old_pid"
    deadline=$((SECONDS + 60))
    while matches_jar "$old_pid"; do
        (( SECONDS < deadline )) || die "60 秒内未正常退出，请检查 PID $old_pid。"
        sleep 1
    done
fi
sockets=$(listeners)
[[ -z $sockets && -z $(running_pid) ]] || die "实例已重新出现或 9090 仍被占用。"

# 让 setsid 原地执行 Java，使终端 Ctrl+C 只结束日志查看，$! 仍是服务 PID。
set +m
nohup setsid systemd-cat -t gas-admin "$java" -jar "$jar" \
    --spring.profiles.active=prod "--server.address=$bind_address" --server.port=9090 \
    </dev/null >/dev/null 2>&1 9>&- &
pid=$!
printf '%s\n' "$pid" > "$pid_file"
printf '正在启动 gas-admin（PID %s），等待 H5 业务就绪…\n' "$pid"
if (( follow_logs )); then
    printf '显示 %s 最近 20 行并实时跟踪；Ctrl+C 退出查看，服务继续运行。\n' "$log_file"
    tail -n 20 -F --pid="$pid" -- "$log_file" 9>&- &
    log_pid=$!
    trap 'kill "$log_pid" 2>/dev/null || :; wait "$log_pid" 2>/dev/null || :' EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    trap 'exit 129' HUP
fi
deadline=$((SECONDS + 120))
while (( SECONDS < deadline )); do
    if ! kill -0 "$pid" 2>/dev/null; then
        rm -f -- "$pid_file"
        if (( follow_logs )); then wait "$log_pid" || :; trap - EXIT; fi
        die "启动失败。请查看 $log_file 或 journalctl -t gas-admin -n 60"
    fi
    if matches_jar "$pid"; then
        sockets=$(listeners)
        if [[ $sockets == *"pid=$pid,"* ]] && \
                [[ $(curl --noproxy '*' -s -o /dev/null -w '%{http_code}' --max-time 2 "$probe_url") == 204 ]]; then
            printf 'gas-admin 已启动（PID %s，监听 %s:9090，业务就绪 HTTP 204）。\n日志：%s\n' "$pid" "$bind_address" "$log_file"
            exec 9>&-
            if (( follow_logs )); then wait "$log_pid"; trap - EXIT; fi
            exit 0
        fi
    fi
    sleep 1
done
die "120 秒内H5 业务未就绪。请检查 PID $pid 和 $log_file。"
