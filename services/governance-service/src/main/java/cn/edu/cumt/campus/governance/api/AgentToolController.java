package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.application.ReportService;
import cn.edu.cumt.campus.governance.application.TicketWorkflowService;
import cn.edu.cumt.campus.governance.domain.AdminTicketPage;
import cn.edu.cumt.campus.governance.domain.AgentReportScopeView;
import cn.edu.cumt.campus.governance.domain.HealthEventDetailView;
import cn.edu.cumt.campus.governance.domain.HealthEventPage;
import cn.edu.cumt.campus.governance.domain.TicketDetailView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 只读业务工具接口（E-API-22~E-API-26）：供统一 Agent 调用的工单、健康事件与报告范围解析工具。
 * 仅允许 SERVICE_C 与 GOVERNANCE_ADMIN 调用；所有接口只读，不创建或修改工单、健康事件、报告任务与文件。
 */
@RestController
public class AgentToolController {

    private static final String BASE_PATH = "/api/v1/governance/agent-tools";

    private final TicketWorkflowService ticketWorkflowService;
    private final HealthDiagnosisService healthDiagnosisService;
    private final ReportService reportService;

    /**
     * 创建 {@link AgentToolController} 实例并注入所需依赖。
     *
     * @param ticketWorkflowService  工单查询服务
     * @param healthDiagnosisService 健康事件查询服务
     * @param reportService          报告范围解析服务
     */
    public AgentToolController(
            TicketWorkflowService ticketWorkflowService,
            HealthDiagnosisService healthDiagnosisService,
            ReportService reportService
    ) {
        this.ticketWorkflowService = ticketWorkflowService;
        this.healthDiagnosisService = healthDiagnosisService;
        this.reportService = reportService;
    }

    /**
     * 工单只读列表工具（E-API-22）。
     *
     * @param authorization  Authorization 请求头（Bearer 令牌）
     * @param page           页码（从 1 开始，默认 1）
     * @param pageSize       每页条数（默认 20，最大 100）
     * @param roomId         教室标识过滤条件
     * @param status         状态过滤条件
     * @param type           问题类型过滤条件
     * @param servletRequest 当前 HTTP 请求
     * @return 工单分页结果信封
     */
    @GetMapping(path = BASE_PATH + "/tickets", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AdminTicketPage>> tickets(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "pageSize", required = false) Integer pageSize,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "type", required = false) String type,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        AdminTicketPage result = ticketWorkflowService.listTicketsForAgent(
                authorization, page, pageSize, roomId, status, type, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }

    /**
     * 工单只读详情工具（E-API-23）。
     *
     * @param authorization  Authorization 请求头（Bearer 令牌）
     * @param ticketNo       工单号
     * @param servletRequest 当前 HTTP 请求
     * @return 工单详情信封
     */
    @GetMapping(path = BASE_PATH + "/tickets/{ticketNo}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TicketDetailView>> ticketDetail(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("ticketNo") String ticketNo,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        TicketDetailView result = ticketWorkflowService.getTicketForAgent(authorization, ticketNo, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }

    /**
     * 健康事件只读列表工具（E-API-24）。
     *
     * @param authorization  Authorization 请求头（Bearer 令牌）
     * @param page           页码（从 1 开始，默认 1）
     * @param pageSize       每页条数（默认 20，最大 100）
     * @param roomId         教室标识过滤条件
     * @param status         状态过滤条件
     * @param servletRequest 当前 HTTP 请求
     * @return 健康事件分页结果信封
     */
    @GetMapping(path = BASE_PATH + "/health-events", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<HealthEventPage>> healthEvents(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "pageSize", required = false) Integer pageSize,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "status", required = false) String status,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        HealthEventPage result = healthDiagnosisService.listEventsForAgent(
                authorization, page, pageSize, roomId, status, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }

    /**
     * 健康事件只读详情工具（E-API-25）。
     *
     * @param authorization  Authorization 请求头（Bearer 令牌）
     * @param eventId        健康事件标识
     * @param servletRequest 当前 HTTP 请求
     * @return 健康事件详情信封
     */
    @GetMapping(path = BASE_PATH + "/health-events/{eventId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<HealthEventDetailView>> healthEventDetail(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("eventId") String eventId,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        HealthEventDetailView result = healthDiagnosisService.getEventForAgent(authorization, eventId, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }

    /**
     * 报告范围只读解析工具（E-API-26）：解析结构化范围或自然语言提示，不创建报告任务、不写库、不导出文件。
     *
     * @param authorization  Authorization 请求头（Bearer 令牌）
     * @param fromText       起始时间文本
     * @param toText         结束时间文本
     * @param roomIdText     教室标识文本
     * @param promptText     自然语言报告范围描述
     * @param servletRequest 当前 HTTP 请求
     * @return 规范化报告范围只读视图
     */
    @GetMapping(path = BASE_PATH + "/report-scope", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AgentReportScopeView>> reportScope(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "from", required = false) String fromText,
            @RequestParam(value = "to", required = false) String toText,
            @RequestParam(value = "roomId", required = false) String roomIdText,
            @RequestParam(value = "prompt", required = false) String promptText,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        AgentReportScopeView result = reportService.parseScopeForAgent(
                authorization, fromText, toText, roomIdText, promptText, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }
}
