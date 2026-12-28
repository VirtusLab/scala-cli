package scala.cli.compilersettings;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The settings of the Scala compiler found on the classpath (Scala 2 or Scala 3). */
interface CompilerSettings {

  /** Outcome of one {@code processArguments(tokens, processAll = false)} round. */
  final class Step {
    /** The tokens left, from the first one the compiler didn't consume. */
    final List<String> rest;
    /**
     * How many tokens at the head of {@link #rest} are the compiler's all the same: an option it
     * rejected, with its value (Scala 2), or a token it throws on.
     */
    final int rejected;

    final List<String> warnings;

    Step(List<String> rest, int rejected, List<String> warnings) {
      this.rest = rest;
      this.rejected = rejected;
      this.warnings = warnings;
    }
  }

  /** Consumes options from the head of {@code tokens}, up to the first token not an option. */
  Step step(List<String> tokens) throws ReflectiveOperationException;

  /** Whether the compiler would only print something (help, phases, version, …) and exit. */
  boolean printsAndExits(List<String> tokens) throws ReflectiveOperationException;

  /** Loads the settings of the compiler on the classpath, or of its REPL. */
  static CompilerSettings load(boolean repl) throws ReflectiveOperationException {
    // only the probes are guarded: a class missing later (e.g. the REPL's) is reported as such
    if (ScalaBridge.classExists("dotty.tools.dotc.config.Settings$SettingGroup"))
      return new Scala3(repl);
    if (ScalaBridge.classExists("scala.tools.nsc.Settings")) return new Scala2(repl);
    throw new IllegalStateException("No supported Scala compiler on the classpath");
  }

  /** Scala 3, whose REPL has settings of its own since scala/scala3#27687. */
  final class Scala3 implements CompilerSettings {

    private final Object group;

    // The settings come from the driver's initial context, as the driver takes them: the settings
    // object's binary name changed in 3.4.2 and again in 3.10.2-RC1 (scala/scala3#27005).
    Scala3(boolean repl) throws ReflectiveOperationException {
      Object driver =
          repl
              ? newReplDriver()
              : Class.forName("dotty.tools.dotc.Driver").getConstructor().newInstance();
      group = ScalaBridge.call(ScalaBridge.call(driver, "initCtx"), "settings");
    }

    // The constructor's default arguments differ between versions; -usejavacp because building the
    // driver looks for the Scala library, which is on this JVM's class path.
    private static Object newReplDriver() throws ReflectiveOperationException {
      Class<?> driverClass = Class.forName("dotty.tools.repl.ReplDriver");
      for (Constructor<?> ctor : driverClass.getConstructors()) {
        Class<?>[] params = ctor.getParameterTypes();
        if (params.length > 0 && params[0] == String[].class) {
          Object[] args = new Object[params.length];
          args[0] = new String[] {"-usejavacp"};
          for (int i = 1; i < params.length; i++)
            args[i] = driverClass.getMethod("$lessinit$greater$default$" + (i + 1)).invoke(null);
          return ctor.newInstance(args);
        }
      }
      throw new IllegalStateException("No ReplDriver(String[], ...) constructor");
    }

    private Object processArguments(List<String> tokens, boolean processAll)
        throws ReflectiveOperationException {
      Object defaults = ScalaBridge.call(group, "defaultState");
      for (Method m : group.getClass().getMethods())
        if (m.getName().equals("processArguments")
            && m.getParameterCount() == 3
            && m.getParameterTypes()[0].getName().equals("scala.collection.immutable.List"))
          return m.invoke(group, ScalaBridge.toScalaList(tokens), processAll, defaults);
      throw new IllegalStateException("No processArguments(List, Boolean, SettingsState) on " + group.getClass());
    }

    @Override
    public Step step(List<String> tokens) throws ReflectiveOperationException {
      Object summary = processArguments(tokens, false);
      return new Step(
          ScalaBridge.stringsFromScala(ScalaBridge.call(summary, "arguments")),
          0,
          ScalaBridge.stringsFromScala(ScalaBridge.call(summary, "warnings")));
    }

    // as CliCommand.checkUsage: -version is checked apart from isHelpFlag
    @Override
    public boolean printsAndExits(List<String> tokens) throws ReflectiveOperationException {
      Object summary = processArguments(tokens, true);
      Object settingsState = ScalaBridge.call(summary, "sstate");
      Object version = ScalaBridge.call(group, "version");
      if (Boolean.TRUE.equals(ScalaBridge.method(version, "valueIn", 1).invoke(version, settingsState)))
        return true;
      Object command = ScalaBridge.moduleOrNull("dotty.tools.dotc.ScalacCommand$");
      if (command == null) throw new IllegalStateException("No dotty.tools.dotc.ScalacCommand");
      // the first parameter's type is the settings class of this compiler version
      for (Method m : command.getClass().getMethods())
        if (m.getName().equals("isHelpFlag")
            && m.getParameterCount() == 2
            && m.getParameterTypes()[0].isInstance(group))
          return (Boolean) m.invoke(command, group, settingsState);
      throw new IllegalStateException("No isHelpFlag(settings, state) on " + command.getClass());
    }
  }

  /** Scala 2, through {@code scala.tools.nsc.Settings}. */
  final class Scala2 implements CompilerSettings {

    private final List<String> errors = new ArrayList<>();
    private final String settingsClassName;
    private final Object settings;

    // the REPL's options are the compiler's plus the runner's (-i, -e, -save, …)
    Scala2(boolean repl) throws ReflectiveOperationException {
      settingsClassName =
          repl ? "scala.tools.nsc.GenericRunnerSettings" : "scala.tools.nsc.Settings";
      settings = newSettings(errors);
    }

    private Object newSettings(List<String> errorSink) throws ReflectiveOperationException {
      Class<?> settingsClass = Class.forName(settingsClassName);
      Constructor<?> ctor = settingsClass.getConstructor(Class.forName("scala.Function1"));
      return ctor.newInstance(ScalaBridge.stringFunction(errorSink::add));
    }

    @Override
    public Step step(List<String> tokens) throws ReflectiveOperationException {
      errors.clear();
      Object result =
          ScalaBridge.method(settings, "processArguments", 2)
              .invoke(settings, ScalaBridge.toScalaList(tokens), false);
      List<String> rest =
          ScalaBridge.stringsFromScala(result.getClass().getMethod("_2").invoke(result));
      return new Step(rest, rejected(rest), Collections.emptyList());
    }

    private int rejected(List<String> rest) throws ReflectiveOperationException {
      if (errors.isEmpty() || rest.isEmpty() || !rest.get(0).startsWith("-")) return 0;
      String head = rest.get(0);
      int colon = head.indexOf(':');
      Object setting = lookup(colon < 0 ? head : head.substring(0, colon));
      if (setting == null && colon >= 0) setting = lookup(head);
      if (setting == null) return 0;
      return colon < 0 && rest.size() > 1 && readsNextToken(setting, rest.get(1)) ? 2 : 1;
    }

    // Mirrors tryToSet (MutableSettings.scala) for -name value: only Int and Choice settings read a
    // value and then reject it; String and Path settings reject only a missing value.
    private static boolean readsNextToken(Object setting, String next) {
      return isA(setting, "IntSetting") || isA(setting, "ChoiceSetting") && !next.startsWith("-");
    }

    private static boolean isA(Object setting, String nestedClass) {
      try {
        return Class.forName("scala.tools.nsc.settings.MutableSettings$" + nestedClass)
            .isInstance(setting);
      } catch (ClassNotFoundException e) {
        return false;
      }
    }

    private Object lookup(String name) throws ReflectiveOperationException {
      return ScalaBridge.unwrapOption(
          ScalaBridge.method(settings, "lookupSetting", 1).invoke(settings, name));
    }

    // as CompilerCommand.shouldStopWithInfo, minus its expansion of @file, which Scala CLI does
    @Override
    public boolean printsAndExits(List<String> tokens) throws ReflectiveOperationException {
      Object fresh = newSettings(new ArrayList<>());
      ScalaBridge.method(fresh, "processArguments", 2)
          .invoke(fresh, ScalaBridge.toScalaList(tokens), true);
      return (Boolean) ScalaBridge.call(fresh, "isInfo");
    }
  }
}
