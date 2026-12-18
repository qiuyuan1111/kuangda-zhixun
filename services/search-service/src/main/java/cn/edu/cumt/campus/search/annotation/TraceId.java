package cn.edu.cumt.campus.search.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记请求参数中的 X-Trace-Id（可由网关/公共组件注入，缺省由服务端生成 UUID）。
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface TraceId {
}
