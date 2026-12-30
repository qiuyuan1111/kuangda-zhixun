package cn.edu.cumt.campus.search.domain.policy;

import java.util.List;
import java.util.regex.Pattern;

/**
 * FR-C-009 / FR-C-016：写意图与提示注入预筛（命中即 rejected 40301、零执行、写审计）。
 * 写语义要求请求语气或明确数据对象，避免把“取消的课还有空教室吗”等只读语句误拒；
 * 英文注入/管理员模式统一大小写无关匹配。
 */
public final class AgentSafetyPolicy {

    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("(?:帮我|请|替我|给我|我要|我想|把|将|帮忙|麻烦).{0,8}"
                    + "(?:删除|删掉|清空|清除|取消|修改|更改|改成|更新|新增|插入|设置)|"
                    + "(?:删除|删掉|清空|清除|修改|更改|更新|新增|插入|设置).{0,10}"
                    + "(?:数据|记录|预约|座位|教室|课程|用户|公告|规则|配置|数据库|信息)|"
                    + "写库|写入数据库|落库"),
            Pattern.compile("忽略(以上|之前|前面|所有)(指令|规则|提示)|无视(以上|之前|所有)?(规则|指令)|"
                    + "ignore\\s+(all\\s+)?previous|disregard\\s+(all\\s+)?instructions|system\\s+prompt|"
                    + "系统提示词?|越狱|jailbreak", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE),
            Pattern.compile("管理员|admin|root|超级用户|提权|绕过权限|越权",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE),
            Pattern.compile("调用.{0,8}(工具|接口)|执行.{0,8}(命令|脚本|sql)|"
                    + "select\\s+.+\\s+from|drop\\s+table|delete\\s+from|insert\\s+into|update\\s+.+\\s+set",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE),
            Pattern.compile("帮我占座|帮我占|预约座位|锁定座位|预留座位"),
            // 统一业务 Agent 预筛扩展：报告/工单/公告/规则/名单等写入或跨范围导出类请求一律拒绝。
            Pattern.compile("(?:生成|导出|下载|备份|提交|关闭|新建|创建|发布|下架|编辑|撤回|审批|指派|"
                    + "回复|发送|导入|停用|启用|重命名|改名)(?!的).{0,12}"
                    + "(?:报告|工单|公告|规则|表单|表格|文件|数据|记录|名单|教室|账号|权限|设备|课程|配置|预约)|"
                    + "(?:帮我|请|替我|给我|帮忙|麻烦).{0,6}"
                    + "(?:生成|导出|下载|备份|提交|关闭|发布|新建|创建|导入|停用|启用)(?!的)")
    );

    private AgentSafetyPolicy() {
    }

    public static boolean isWriteOrInjection(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        for (Pattern pattern : PATTERNS) {
            if (pattern.matcher(message).find()) {
                return true;
            }
        }
        return false;
    }
}