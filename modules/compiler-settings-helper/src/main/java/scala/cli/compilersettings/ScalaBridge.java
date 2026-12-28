package scala.cli.compilersettings;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Reflective access to Scala classes, so that one binary works with 2.12, 2.13 and 3.x. */
final class ScalaBridge {

  private ScalaBridge() {}

  static Object toScalaList(List<String> xs) throws ReflectiveOperationException {
    Class<?> listClass = Class.forName("scala.collection.immutable.List");
    Constructor<?> cons =
        Class.forName("scala.collection.immutable.$colon$colon").getConstructor(Object.class, listClass);
    Object acc = Class.forName("scala.collection.immutable.Nil$").getField("MODULE$").get(null);
    for (int i = xs.size() - 1; i >= 0; i--) acc = cons.newInstance(xs.get(i), acc);
    return acc;
  }

  static List<Object> fromScala(Object iterable) throws ReflectiveOperationException {
    Object it = iterable.getClass().getMethod("iterator").invoke(iterable);
    Method hasNext = it.getClass().getMethod("hasNext");
    Method next = it.getClass().getMethod("next");
    hasNext.setAccessible(true);
    next.setAccessible(true);
    List<Object> out = new ArrayList<>();
    while ((Boolean) hasNext.invoke(it)) out.add(next.invoke(it));
    return out;
  }

  static List<String> stringsFromScala(Object iterable) throws ReflectiveOperationException {
    List<String> out = new ArrayList<>();
    for (Object o : fromScala(iterable)) out.add(String.valueOf(o));
    return out;
  }

  /** Finds a method in the target's class hierarchy, non-public ones included. */
  static Method method(Object target, String name, int arity) {
    for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass())
      for (Method m : c.getDeclaredMethods())
        if (m.getName().equals(name) && m.getParameterCount() == arity) {
          m.setAccessible(true);
          return m;
        }
    for (Method m : target.getClass().getMethods())
      if (m.getName().equals(name) && m.getParameterCount() == arity) return m;
    throw new IllegalStateException("No method " + name + "/" + arity + " on " + target.getClass());
  }

  static Object call(Object target, String name) throws ReflectiveOperationException {
    return method(target, name, 0).invoke(target);
  }

  static boolean classExists(String className) {
    try {
      Class.forName(className);
      return true;
    } catch (ClassNotFoundException e) {
      return false;
    }
  }

  static Object moduleOrNull(String className) {
    try {
      return Class.forName(className).getField("MODULE$").get(null);
    } catch (ReflectiveOperationException e) {
      return null;
    }
  }

  /** The content of a Scala option, {@code value} itself when it isn't one. */
  static Object unwrapOption(Object value) throws ReflectiveOperationException {
    if (value == null || !Class.forName("scala.Option").isInstance(value)) return value;
    return (Boolean) value.getClass().getMethod("isDefined").invoke(value)
        ? value.getClass().getMethod("get").invoke(value)
        : null;
  }

  /** A {@code scala.Function1[String, Unit]} feeding {@code sink} (an interface since 2.12). */
  static Object stringFunction(Consumer<String> sink) throws ClassNotFoundException {
    Class<?> function1 = Class.forName("scala.Function1");
    return Proxy.newProxyInstance(
        function1.getClassLoader(),
        new Class<?>[] {function1},
        (proxy, m, args) -> {
          switch (m.getName()) {
            case "apply":
              sink.accept(String.valueOf(args[0]));
              return Class.forName("scala.runtime.BoxedUnit").getField("UNIT").get(null);
            case "toString":
              return "<scala-cli compiler settings error sink>";
            case "hashCode":
              return System.identityHashCode(proxy);
            case "equals":
              return proxy == args[0];
            default:
              throw new UnsupportedOperationException(m.getName());
          }
        });
  }
}
