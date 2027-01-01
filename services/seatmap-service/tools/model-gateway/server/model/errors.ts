export type ModelFailureReason =
  | 'NOT_CONFIGURED'
  | 'AUTH'
  | 'RATE_LIMIT'
  | 'ENDPOINT'
  | 'UPSTREAM'
  | 'TIMEOUT'
  | 'NETWORK'
  | 'REDIRECT'
  | 'INVALID_RESPONSE'
  | 'INVALID_SCHEMA'
  | 'BAD_REQUEST'
  | 'INPUT_REJECTED'
  | 'BUSY'
  | 'LOCAL_RATE_LIMIT'

const ERROR_META: Record<ModelFailureReason, { status: number; code: number; message: string }> = {
  NOT_CONFIGURED: { status: 503, code: 50303, message: '模型增强未配置，当前使用本地规则' },
  AUTH: { status: 502, code: 50201, message: '模型鉴权失败，请检查 API Key' },
  RATE_LIMIT: { status: 503, code: 50202, message: '模型服务限流，请稍后再试' },
  ENDPOINT: { status: 502, code: 50203, message: '接口地址、路径或模型名可能不正确，请检查配置' },
  UPSTREAM: { status: 502, code: 50204, message: '模型服务暂时不可用' },
  TIMEOUT: { status: 504, code: 50401, message: '模型响应超时' },
  NETWORK: { status: 502, code: 50205, message: '无法连接模型服务，请检查网络或接口地址' },
  REDIRECT: { status: 502, code: 50206, message: '接口地址发生跳转，已拒绝转发密钥' },
  INVALID_RESPONSE: { status: 502, code: 50207, message: '模型返回内容无法解析为约定结构' },
  INVALID_SCHEMA: { status: 502, code: 50208, message: '模型返回字段不符合约定，已拒绝使用' },
  BAD_REQUEST: { status: 400, code: 40002, message: '模型解析请求参数不合法' },
  INPUT_REJECTED: { status: 400, code: 40003, message: '输入包含疑似密钥、令牌或超出长度限制，已拒绝外发' },
  BUSY: { status: 429, code: 42902, message: '已有模型请求正在处理，请稍候再试' },
  LOCAL_RATE_LIMIT: { status: 429, code: 42903, message: '模型请求过于频繁，请稍候再试' },
}

export class ModelError extends Error {
  readonly reason: ModelFailureReason
  readonly status: number
  readonly code: number

  constructor(reason: ModelFailureReason, message?: string) {
    const meta = ERROR_META[reason]
    super(message ?? meta.message)
    this.name = 'ModelError'
    this.reason = reason
    this.status = meta.status
    this.code = meta.code
  }
}

export function statusForModelReason(reason: ModelFailureReason): { status: number; code: number; message: string } {
  return { ...ERROR_META[reason] }
}
