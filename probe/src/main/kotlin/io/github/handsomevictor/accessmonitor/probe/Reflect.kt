package io.github.handsomevictor.accessmonitor.probe

import java.lang.reflect.Method

/**
 * 反射的小工具。探针要调用的几个接口不在公开 SDK 里，只能用反射。
 *
 * 这里只做"找方法"和"调用"，不绕过任何系统限制。方法被系统藏起来时会抛 NoSuchMethodException，
 * 探针把它如实记下来，这正是 P3 要回答的问题。
 */
internal object Reflect {

    fun method(owner: Class<*>, name: String, vararg parameterTypes: Class<*>): Method = owner.getMethod(name, *parameterTypes)

    /** 调用一个已经找到的方法。参数可以是 null。 */
    fun invoke(method: Method, target: Any, vararg args: Any?): Any? = method.invoke(target, *args)

    /** 调用一个没有参数的方法。 */
    fun call(target: Any, name: String): Any? = target.javaClass.getMethod(name).invoke(target)

    /** 调用一个只有一个 int 参数的方法。 */
    fun callWithInt(target: Any, name: String, value: Int): Any? =
        target.javaClass.getMethod(name, Int::class.javaPrimitiveType).invoke(target, value)
}
