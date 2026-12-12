import org.junit.After
import org.junit.Before
import org.junit.Test
import java.lang.reflect.InvocationTargetException

fun main(args: Array<String>) {
    var passed = 0; var failed = 0
    for (cn in args) {
        val cls = Class.forName(cn)
        val methods = cls.declaredMethods.sortedBy { it.name }
        for (m in methods.filter { it.isAnnotationPresent(Test::class.java) }) {
            val inst = cls.getDeclaredConstructor().newInstance()
            try {
                methods.filter { it.isAnnotationPresent(Before::class.java) }.forEach { it.invoke(inst) }
                try { m.invoke(inst) } finally { methods.filter { it.isAnnotationPresent(After::class.java) }.forEach { it.invoke(inst) } }
                println("PASS  ${cls.simpleName}.${m.name}"); passed++
            } catch (e: InvocationTargetException) {
                println("FAIL  ${cls.simpleName}.${m.name}: ${e.targetException}"); failed++
            } catch (e: Throwable) {
                println("FAIL  ${cls.simpleName}.${m.name}: $e"); failed++
            }
        }
    }
    println("\n$passed passed, $failed failed")
    if (failed > 0) System.exit(1)
}
