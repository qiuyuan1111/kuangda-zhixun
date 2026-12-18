package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.agent.AgentParseContext;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;

/**
 * 自然语言槽位解析端口（FR-C-008 / FR-C-016）：模型/解析器只做槽位抽取，不生成、不修改数值。
 * 具体实现可替换为外部 LLM 适配器；默认实现为确定性本地解析器。
 */
public interface IntentParserPort {

    ParsedIntent parse(String message, AgentParseContext context);
}
