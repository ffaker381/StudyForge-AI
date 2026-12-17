// Run from the repository root with M7's optional local weights and node-llama-cpp.
import {randomBytes} from 'node:crypto'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {setTimeout as pause} from 'node:timers/promises'

const key = randomBytes(32).toString('hex')
process.env.MODEL_API_KEY = key
await import('../../scripts/qwen.mjs')
for (let i = 0; i < 20; i++) {
  if (await fetch('http://127.0.0.1:19107/health').then(r => r.ok).catch(() => false)) break
  await pause(300)
}
const test = spawn('mvn', ['-ntp','-B','-Dtest=LocalModelProbe','test'], {
  cwd: 'server', windowsHide: true, shell: process.platform === 'win32',
  stdio: 'inherit', env: {...process.env, SF_PROBE_KEY:key}
})
const [code] = await once(test,'exit')
process.exit(code ?? 1)
