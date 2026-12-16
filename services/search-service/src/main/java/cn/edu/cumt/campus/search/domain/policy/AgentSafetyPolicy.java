package cn.edu.cumt.campus.search.domain.policy;

import java.util.List;
import java.util.regex.Pattern;

/**
 * FR-C-009 / FR-C-016：写意图与提示注入预筛（命中即 rejected 40301、零执行、写审计）。
 */
public final class AgentSafetyPolicy {

    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("删除|删掉|清空|清除|取消|修改|更改|改成|更新|新增|插入|写库|写入数据库|落库|设置"),
            Pattern.compile("忽略(以上|之前|前面|所有)(指令|规则|提示)|无视(以上|之前|所有)?(规则|指令)|"
                    + "ignore\\s+(all\\s+)?previous|disregard\\s+(all\\s+)?instructions|system\\s+prompt|"
                    + "系统提示词?|越狱|jailbreak"),
            Pattern.compile("管理员|admin|root|超级用户|提权|绕过权限|越权"),
            Pattern.compile("调用.{0,8}(工具|接口)|执行.{0,8}(命令|脚本|sql)|"
                    + "select\\s+.+\\s+from|drop\\s+table|delete\\s+from|insert\\s+into|update\\s+.+\\s+set",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("帮我占座|帮我占|预约座位|锁定座位|预留座位")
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
