package cn.edu.cumt.campus.resource.infrastructure.persistence.type;

import org.hibernate.type.descriptor.ValueBinder;
import org.hibernate.type.descriptor.ValueExtractor;
import org.hibernate.type.descriptor.WrapperOptions;
import org.hibernate.type.descriptor.java.JavaType;
import org.hibernate.type.descriptor.jdbc.TinyIntJdbcType;
import org.hibernate.type.spi.TypeConfiguration;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

/**
 * 对齐 MySQL 冻结迁移中的 TINYINT UNSIGNED（范围 0..255）：
 * - schema 校验期望 JDBC TINYINT（匹配 tinyint unsigned 的元数据）；
 * - 运行时以 Java int 绑定/读取，避免 Hibernate 默认 Byte 绑定对 128..255 产生符号回绕；
 * 需要容纳无符号上限的极值列在实体 @Column(columnDefinition = "INT") 中仅对测试 H2 create-drop 放宽存储类型；
 * MySQL 生产启动走 ddl-auto=validate，不会执行该 columnDefinition，校验仍按 TINYINT 对齐冻结迁移。
 */
public class UnsignedTinyIntJdbcType extends TinyIntJdbcType {

    public static final UnsignedTinyIntJdbcType INSTANCE = new UnsignedTinyIntJdbcType();

    @Override
    @SuppressWarnings("unchecked")
    public <T> JavaType<T> getJdbcRecommendedJavaTypeMapping(Integer length,
                                                             Integer scale,
                                                             TypeConfiguration typeConfiguration) {
        return (JavaType<T>) typeConfiguration.getJavaTypeRegistry().getDescriptor(Integer.class);
    }

    @Override
    public Class<?> getPreferredJavaTypeClass(WrapperOptions options) {
        return Integer.class;
    }

    @Override
    public <X> ValueBinder<X> getBinder(JavaType<X> javaType) {
        return new ValueBinder<>() {
            @Override
            public void bind(PreparedStatement st, X value, int index, WrapperOptions options) throws SQLException {
                if (value == null) {
                    st.setNull(index, Types.TINYINT);
                } else {
                    st.setInt(index, ((Number) value).intValue());
                }
            }

            @Override
            public void bind(CallableStatement st, X value, String name, WrapperOptions options) throws SQLException {
                if (value == null) {
                    st.setNull(name, Types.TINYINT);
                } else {
                    st.setInt(name, ((Number) value).intValue());
                }
            }
        };
    }

    @Override
    public <X> ValueExtractor<X> getExtractor(JavaType<X> javaType) {
        return new ValueExtractor<>() {
            @Override
            @SuppressWarnings("unchecked")
            public X extract(ResultSet rs, int index, WrapperOptions options) throws SQLException {
                int value = rs.getInt(index);
                return rs.wasNull() ? null : (X) Integer.valueOf(value);
            }

            @Override
            @SuppressWarnings("unchecked")
            public X extract(CallableStatement st, int index, WrapperOptions options) throws SQLException {
                int value = st.getInt(index);
                return st.wasNull() ? null : (X) Integer.valueOf(value);
            }

            @Override
            @SuppressWarnings("unchecked")
            public X extract(CallableStatement st, String name, WrapperOptions options) throws SQLException {
                int value = st.getInt(name);
                return st.wasNull() ? null : (X) Integer.valueOf(value);
            }
        };
    }
}
