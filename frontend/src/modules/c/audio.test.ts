import { describe, expect, it } from 'vitest'
import {
  applyTranscription,
  downsampleTo16k,
  encodePcmWav,
  mixToMono,
  validateRecordingDuration,
} from './audio'

describe('C 语音转写纯函数', () => {
  it('编码 16kHz 单声道 16-bit PCM WAV 并保留样本', async () => {
    const blob = encodePcmWav(new Float32Array([0, 1, -1]))
    const view = new DataView(await blob.arrayBuffer())
    expect(blob.type).toBe('audio/wav')
    expect(blob.size).toBe(50)
    expect(view.getUint32(24, true)).toBe(16000)
    expect(view.getUint16(22, true)).toBe(1)
    expect(view.getUint16(34, true)).toBe(16)
    expect(view.getInt16(46, true)).toBe(32767)
    expect(view.getInt16(48, true)).toBe(-32768)
  })

  it('多声道混为单声道并线性降采样', () => {
    expect([...mixToMono([new Float32Array([1, 0]), new Float32Array([0, 1])])]).toEqual([0.5, 0.5])
    const downsampled = downsampleTo16k(new Float32Array([0, 1, 0]), 48000)
    expect(downsampled.length).toBe(1)
    expect(downsampled[0]).toBe(0)
    expect(downsampleTo16k(new Float32Array([0.25]), 16000)[0]).toBe(0.25)
  })

  it('校验 1～10 秒边界并仅回填非空识别文本', () => {
    expect(validateRecordingDuration(1000)).toBeNull()
    expect(validateRecordingDuration(10000)).toBeNull()
    expect(validateRecordingDuration(999)).toContain('不足')
    expect(validateRecordingDuration(10001)).toContain('超过')
    expect(applyTranscription('原输入', ' 识别结果 ')).toBe('识别结果')
    expect(applyTranscription('原输入', '  ')).toBe('原输入')
  })
})
