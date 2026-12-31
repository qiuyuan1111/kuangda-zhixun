// 仅在手动运行时创建模板。已有配置一律保留。
import { mkdir, writeFile } from 'node:fs/promises'
import { dirname } from 'node:path'
import { defaultModelConfigPath } from '../server/model/config.ts'

const file = defaultModelConfigPath()
await mkdir(dirname(file), { recursive: true, mode: 0o700 })
try {
  const example = { baseUrl: 'https://api.deepseek.com', model: 'deepseek-flash', apiKey: '' }
  await writeFile(file, JSON.stringify(example, null, 2) + '\n', { flag: 'wx', mode: 0o600 })
  console.log('已创建配置模板。用文本编辑器在本机填写 apiKey，保存后重启服务。')
} catch (error) {
  if (error.code !== 'EEXIST') throw error
  console.log('已有配置，未改动。请在本机核对服务地址和模型名。')
}
console.log(file)
