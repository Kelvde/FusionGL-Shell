package androidx.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 本地手写 Keep 注解，签名与 androidx.annotation.Keep 完全一致。
 * 仅用于让标准答案桥接类无需任何 androidx 依赖即可原样编译（R8 规则仍可识别 CLASS 保留注解）。
 */
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR,
        ElementType.FIELD, ElementType.PACKAGE, ElementType.PARAMETER,
        ElementType.LOCAL_VARIABLE})
public @interface Keep {
}
