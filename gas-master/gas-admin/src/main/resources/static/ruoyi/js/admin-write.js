// Session storage is scoped to the signed-in operator and this operation.
function bindAdminWrite(form, url, actor) {
    const key = "gas-admin-write:v1:" + actor + ":" + url + ":" + (form.elements.templateId?.value || "");
    function read() {
        const raw = sessionStorage.getItem(key);
        return raw === null ? null : JSON.parse(raw);
    }
    function restore(saved) {
        new URLSearchParams(saved.data).forEach(function(value, name) {
            if (form.elements[name]) form.elements[name].value = value;
        });
    }
    const pending = read();
    if (pending) restore(pending);
    return function submit() {
        const previous = read();
        const data = $(form).serialize();
        if (previous && !previous.editable && previous.data !== data) {
            restore(previous);
            $.modal.alertWarning("已恢复上次提交内容。请先按原内容重试以确认结果。");
            return;
        }
        const command = { id: previous?.id || Array.from(crypto.getRandomValues(new Uint8Array(16)),
            b => b.toString(16).padStart(2, "0")).join(""), data: data };
        sessionStorage.setItem(key, JSON.stringify(command));
        $.operate.save(url, command.data + "&requestId=" + command.id, function(result) {
            const saved = read();
            if (saved?.id !== command.id || saved.data !== command.data) return;
            if (result.code === 0) sessionStorage.removeItem(key);
            else if ((!previous || previous.editable) && result.adminWriteRejected === command.id)
                sessionStorage.setItem(key, JSON.stringify({ ...command, editable: true }));
        });
    };
}
