import { spawn } from 'node:child_process'
import { cp, mkdir, mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'
import config from '../vite.config.js'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const repo = path.resolve(frontend, '..')
const windows = process.platform === 'win32'
const entry = 'com/gas/web/controller/h5/LocalPhoneLogin'
const modules = ['gas-admin', 'gas-business', 'gas-common', 'gas-framework', 'gas-generator', 'gas-quartz', 'gas-system']
let child
let vite

function stopChild() { child?.kill() }

function run(command, args, cwd, { utf8Output = false } = {}) {
  return new Promise((resolve, reject) => {
    const stdio = utf8Output ? ['inherit', 'pipe', 'pipe'] : 'inherit'
    child = spawn(command, args, { cwd, stdio, windowsHide: true })
    if (utf8Output) {
      // Java emits UTF-8. Let Node write Unicode to the Windows console, including prompts without a newline.
      child.stdout.setEncoding('utf8').pipe(process.stdout, { end: false })
      child.stderr.setEncoding('utf8').pipe(process.stderr, { end: false })
    }
    child.once('error', reject)
    child.once('close', (code, signal) => {
      child = undefined
      if (code === 0) resolve()
      else reject(new Error(`${path.basename(command)} 已退出（${signal ?? code}）`))
    })
  })
}

// Keep the running IDE/backend's target classes intact. Only this console class is on the extra loader path.
async function build(buildDir) {
  await cp(path.join(repo, 'pom.xml'), path.join(buildDir, 'pom.xml'))
  await Promise.all(modules.map(async name => {
    const dst = path.join(buildDir, name)
    await mkdir(dst)
    await cp(path.join(repo, name, 'pom.xml'), path.join(dst, 'pom.xml'))
    await cp(path.join(repo, name, 'src/main'), path.join(dst, 'src/main'), { recursive: true })
  }))
  const cli = `gas-admin/src/test/java/${entry}.java`
  await mkdir(path.dirname(path.join(buildDir, cli)), { recursive: true })
  await cp(path.join(repo, cli), path.join(buildDir, cli))
  const args = ['-q', '-pl', 'gas-admin', '-am', '-DskipTests', 'package']
  if (windows) await run('cmd.exe', ['/d', '/c', 'mvn.cmd', ...args], buildDir)
  else await run('mvn', args, buildDir)
}

const buildDir = await mkdtemp(path.join(tmpdir(), 'gas-phone-console-'))
try {
  console.log('正在独立编译本地登录工具（JDK 17、Maven），首次启动可能需要几分钟。')
  await build(buildDir)
  vite = await createServer({
    ...config, root: frontend, configFile: false, cacheDir: 'node_modules/.vite-phone-login',
    plugins: [...config.plugins, {
      name: 'local-phone-console-help',
      configureServer(server) {
        server.middlewares.use('/local-phone-login', (req, res) => {
          const link = /^\/([a-f0-9]{32})\/([a-f0-9]{32})$/.exec(req.url)
          if (!link || req.method !== 'GET') { res.writeHead(404); res.end(); return }
          const [, code, proof] = link
          res.writeHead(302, {
            'Set-Cookie': `gas_wx_${code}=${proof}; Path=/api/h5/wx; HttpOnly; SameSite=Lax; Max-Age=60`,
            'Location': `/mine?h5_code=${code}`,
            'Cache-Control': 'no-store',
            'Referrer-Policy': 'no-referrer'
          })
          res.end()
        })
        server.middlewares.use('/api/h5/wx/authorize', (_req, res) => {
          res.writeHead(200, { 'Content-Type': 'text/plain; charset=UTF-8', 'Cache-Control': 'no-store' })
          res.end('请回到本地登录工具的终端，输入已绑定的手机号，再打开新生成的一次性链接。')
        })
      }
    }],
    server: {
      ...config.server, host: '127.0.0.1', port: 5301, strictPort: true, fs: { allow: [frontend] },
      proxy: { '/api': { ...config.server.proxy['/api'], target: 'http://127.0.0.1:9091' } }
    }
  })
  await vite.listen()
  process.on('SIGINT', stopChild)
  process.on('SIGTERM', stopChild)
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', windows ? 'java.exe' : 'java') : 'java'
  const target = path.join(buildDir, 'gas-admin/target')
  await run(java, ['-Dfile.encoding=UTF-8', '-Dsun.stdout.encoding=UTF-8', '-Dsun.stderr.encoding=UTF-8',
    `-Dloader.path=${path.join(target, 'test-classes')}`,
    `-Dloader.main=${entry.replaceAll('/', '.')}`, '-cp', path.join(target, 'gas-admin.jar'),
    'org.springframework.boot.loader.launch.PropertiesLauncher', ...process.argv.slice(2)], buildDir, { utf8Output: true })
} catch (error) {
  console.error(error.message)
  process.exitCode = 1
} finally {
  process.off('SIGINT', stopChild)
  process.off('SIGTERM', stopChild)
  await vite?.close()
  if (path.dirname(buildDir) === path.resolve(tmpdir()) && path.basename(buildDir).startsWith('gas-phone-console-')) {
    await rm(buildDir, { recursive: true, force: true, maxRetries: 3 })
  }
}
