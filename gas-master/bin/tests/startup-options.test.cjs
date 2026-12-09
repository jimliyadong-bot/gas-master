const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const os = require('node:os')
const path = require('node:path')
const { spawnSync } = require('node:child_process')

const root = path.resolve(__dirname, '../..')
const shell = fs.readFileSync(path.join(root, 'ry.sh'), 'utf8')
// The legacy batch file has non-UTF8 comments; all commands under test are ASCII.
const batch = fs.readFileSync(path.join(root, 'ry.bat'), 'latin1')
let fixture
let probe

function run(executable, args, options = {}) {
  const result = spawnSync(executable, args, { encoding: 'utf8', timeout: 30000, windowsHide: true, ...options })
  assert.ifError(result.error)
  assert.equal(result.status, 0, `${result.stdout}\n${result.stderr}`)
  return result.stdout + result.stderr
}

test.before(() => {
  assert.ok(process.env.JAVA_HOME, 'JAVA_HOME must select JDK 17+; no application or database is started')
  const executable = name => path.join(process.env.JAVA_HOME, 'bin', name + (process.platform === 'win32' ? '.exe' : ''))
  const version = run(executable('java'), ['-version']).match(/version "(\d+)/)
  assert.ok(version && Number(version[1]) >= 17, 'JDK 17+ required')
  fixture = fs.mkdtempSync(path.join(os.tmpdir(), 'gas-jvm-options-'))
  fs.writeFileSync(path.join(fixture, 'JvmOptionsProbe.java'), `
public class JvmOptionsProbe {
    public static void main(String[] args) {
        System.out.println("probe.name=" + System.getProperty("name"));
        System.out.println("probe.timezone=" + System.getProperty("user.timezone"));
        System.out.println("probe.heap=" + Runtime.getRuntime().maxMemory());
        System.out.println("probe.args=" + String.join("|", args));
        System.exit(Integer.parseInt(System.getenv().getOrDefault("GAS_JVM_PROBE_EXIT", "0")));
    }
}
`)
  run(executable('javac'), [path.join(fixture, 'JvmOptionsProbe.java')])
  probe = path.join(fixture, 'probe with spaces.jar')
  run(executable('jar'), ['--create', '--file', probe, '--main-class', 'JvmOptionsProbe', '-C', fixture, 'JvmOptionsProbe.class'])
})

test.after(() => {
  if (fixture) {
    assert.equal(path.dirname(path.resolve(fixture)), path.resolve(os.tmpdir()))
    assert.ok(path.basename(fixture).startsWith('gas-jvm-options-'))
    fs.rmSync(fixture, { recursive: true, force: true })
  }
})

function verifyOptions(output) {
  assert.match(output, /probe\.name=gas-admin\.jar/)
  assert.match(output, /probe\.timezone=Asia\/Shanghai/)
  const heap = Number(output.match(/probe\.heap=(\d+)/)?.[1])
  assert.ok(heap >= 900 * 1024 * 1024 && heap <= 1024 * 1024 * 1024, `-Xmx1024m must take effect: ${heap}`)
  assert.match(output, /\[gc/)
}

test('Bash startup options run on JDK17+ with separate JVM arguments', () => {
  const bash = process.env.GAS_TEST_BASH || (process.platform === 'win32' ? 'C:/Program Files/Git/bin/bash.exe' : 'bash')
  run(bash, ['-n', path.join(root, 'ry.sh').replaceAll('\\', '/')])
  const assignment = shell.split('\n').find(line => line.startsWith('JVM_OPTS='))
  assert.ok(assignment)
  const script = `AppName=gas-admin.jar\n${assignment}\nexec "$JAVA_HOME/bin/java" $JVM_OPTS -jar "$GAS_JVM_PROBE_JAR"\n`
  verifyOptions(run(bash, ['-c', script], {
    env: { ...process.env, JAVA_HOME: process.env.JAVA_HOME.replaceAll('\\', '/'), GAS_JVM_PROBE_JAR: probe.replaceAll('\\', '/') }
  }))
})

test('Windows batch options preserve each property and heap argument', { skip: process.platform !== 'win32' }, () => {
  const assignment = batch.split(/\r?\n/).find(line => line.startsWith('set "JVM_OPTS='))
  assert.ok(assignment, 'set quotes must surround the assignment, not the stored JVM option list')
  assert.match(batch, /start "" javaw %JVM_OPTS% -jar "%AppName%"/)
  const runner = path.join(fixture, 'probe.cmd')
  fs.writeFileSync(runner, `@echo off\r\nset "AppName=gas-admin.jar"\r\n${assignment}\r\n"%JAVA_HOME%\\bin\\java.exe" %JVM_OPTS% -jar "%GAS_JVM_PROBE_JAR%"\r\n`)
  verifyOptions(run(process.env.ComSpec || 'cmd.exe', ['/d', '/c', runner], {
    env: { ...process.env, GAS_JVM_PROBE_JAR: probe }
  }))
})

test('shell checkout uses LF and obsolete JVM options are absent', () => {
  assert.ok(shell.startsWith('#!/usr/bin/env bash\n'))
  assert.ok(!shell.includes('\r'))
  assert.match(fs.readFileSync(path.join(root, '.gitattributes'), 'utf8'), /^\*\.sh text eol=lf$/m)
  for (const content of [shell, batch]) {
    assert.doesNotMatch(content, /PrintGCDateStamps|PrintGCDetails|UseParallelOldGC/)
  }
})

test('Windows dev launcher runs the JAR and returns its exit code', { skip: process.platform !== 'win32' }, () => {
  const checkout = path.join(fixture, 'project with spaces')
  const target = path.join(checkout, 'gas-admin', 'target')
  fs.mkdirSync(path.join(checkout, 'bin'), { recursive: true })
  fs.mkdirSync(target, { recursive: true })
  fs.copyFileSync(path.join(root, 'bin', 'run.bat'), path.join(checkout, 'bin', 'run.bat'))
  fs.copyFileSync(probe, path.join(target, 'gas-admin.jar'))
  const result = spawnSync(process.env.ComSpec, ['/d', '/c', 'bin\\run.bat'], {
    cwd: checkout, env: { ...process.env, GAS_JVM_PROBE_EXIT: '37' }, encoding: 'utf8', timeout: 30000, windowsHide: true
  })
  assert.ifError(result.error)
  assert.equal(result.status, 37, result.stderr)
  assert.match(result.stdout, /probe\.args=--spring\.profiles\.active=dev\|--server\.address=127\.0\.0\.1\|/)
})
