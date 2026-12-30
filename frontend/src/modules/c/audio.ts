export const ASR_SAMPLE_RATE = 16000
export const MAX_RECORDING_MS = 10000

export function validateRecordingDuration(durationMs: number): string | null {
  if (!Number.isFinite(durationMs) || durationMs <= 0) return '无法识别录音时长，请重新录音'
  if (durationMs < 1000) return '录音不足 1 秒，请多说一会儿'
  if (durationMs > MAX_RECORDING_MS) return '录音超过 10 秒，请重新录制'
  return null
}

export function mixToMono(channels: Float32Array[]): Float32Array {
  if (!channels.length || channels[0]!.length === 0) return new Float32Array()
  const output = new Float32Array(channels[0]!.length)
  for (let i = 0; i < output.length; i++) {
    let sum = 0
    for (const channel of channels) sum += channel[i] ?? 0
    output[i] = sum / channels.length
  }
  return output
}

/** 线性插值降到 16 kHz，不引入额外音频依赖。 */
export function downsampleTo16k(input: Float32Array, sourceRate: number): Float32Array {
  if (!Number.isFinite(sourceRate) || sourceRate <= 0) throw new Error('录音采样率无效')
  if (sourceRate === ASR_SAMPLE_RATE) return new Float32Array(input)
  if (input.length === 0) return new Float32Array()
  const outputLength = Math.floor((input.length - 1) * ASR_SAMPLE_RATE / sourceRate) + 1
  const output = new Float32Array(outputLength)
  for (let i = 0; i < outputLength; i++) {
    const position = i * sourceRate / ASR_SAMPLE_RATE
    const left = Math.floor(position)
    const right = Math.min(left + 1, input.length - 1)
    const fraction = position - left
    output[i] = (input[left] ?? 0) * (1 - fraction) + (input[right] ?? 0) * fraction
  }
  return output
}

/** 编码为 16 kHz、单声道、16-bit little-endian PCM WAV。 */
export function encodePcmWav(samples: Float32Array): Blob {
  const dataSize = samples.length * 2
  const buffer = new ArrayBuffer(44 + dataSize)
  const view = new DataView(buffer)
  const text = (offset: number, value: string) => {
    for (let i = 0; i < value.length; i++) view.setUint8(offset + i, value.charCodeAt(i))
  }
  text(0, 'RIFF')
  view.setUint32(4, 36 + dataSize, true)
  text(8, 'WAVE')
  text(12, 'fmt ')
  view.setUint32(16, 16, true)
  view.setUint16(20, 1, true)
  view.setUint16(22, 1, true)
  view.setUint32(24, ASR_SAMPLE_RATE, true)
  view.setUint32(28, ASR_SAMPLE_RATE * 2, true)
  view.setUint16(32, 2, true)
  view.setUint16(34, 16, true)
  text(36, 'data')
  view.setUint32(40, dataSize, true)
  for (let i = 0; i < samples.length; i++) {
    const sample = Math.max(-1, Math.min(1, samples[i] ?? 0))
    view.setInt16(44 + i * 2, sample < 0 ? sample * 0x8000 : sample * 0x7fff, true)
  }
  return new Blob([buffer], { type: 'audio/wav' })
}

/** ASR 只回填文本；空识别结果保留当前输入，绝不触发发送。 */
export function applyTranscription(current: string, recognized: string): string {
  const text = recognized.trim()
  return text || current
}
