package org.jetbrains.annotations

/** 替代 org.jetbrains.annotations.Nullable（仅编译期标记） */
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.FIELD, AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.LOCAL_VARIABLE
)
annotation class Nullable

/** 替代 org.jetbrains.annotations.NotNull */
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.FIELD, AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.LOCAL_VARIABLE
)
annotation class NotNull
