package cn.edu.cumt.campus.search.domain.model.agent;

/**
 * Agent 只读工具的统一描述：名称、用途与只读标记。
 * 工具名仅由服务端按已解析意图选定，大模型不能指定工具。
 */
public record AgentToolDescriptor(String name, String description, boolean readOnly) {
}