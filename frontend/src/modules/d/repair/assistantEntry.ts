import { parsePreferenceText } from '../agent/v3/intent'
import { parseIssueText } from './issueParser'
import type { RepairTaskView } from './repairSession'

/** 普通故障描述也能从选座输入框进入。试算、插座纠正和已有的双提案由规划器处理。 */
export function isSeatIssueDescription(text: string): boolean {
  const command = parsePreferenceText(text)
  if (command.whatIf || command.noRepair || command.powerFault || command.correction ||
      (command.repairRequest && command.reseatRequest) || /只换座|只换位置|只给我换|只要换座/.test(text)) {
    return false
  }
  return parseIssueText(text).intent === 'CREATE_DRAFT'
}

/** 入口只给空白草稿填入描述。手改、在途和已有回执的任务都保持原样。 */
export function canStartIssueAnalysis(task: RepairTaskView): boolean {
  return task.submission.status === 'EDITING' && !task.requiresRebind && !task.analysisBusy &&
    !task.inputText && !task.description && !task.type && task.proposalId === undefined
}
