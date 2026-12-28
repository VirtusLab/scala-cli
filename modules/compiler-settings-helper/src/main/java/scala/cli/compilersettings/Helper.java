package scala.cli.compilersettings;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Asks the Scala compiler on the classpath how it understands command-line tokens (scala-cli#2867).
 * The answer's lines, on stdout, start with the mode:
 *
 * <ul>
 *   <li>{@code split compiler compiler input unknown}: for each token, whether it is the compiler's
 *       (an option or its value), an input, or an option the compiler doesn't know. The tokens
 *       aren't echoed: the JVM may have decoded them differently.
 *   <li>{@code info true}: whether the compiler would only print something and exit.
 * </ul>
 */
public final class Helper {

  private static final String COMPILER = "compiler";
  private static final String INPUT = "input";
  private static final String UNKNOWN = "unknown";

  private Helper() {}

  static List<String> split(CompilerSettings compiler, List<String> tokens)
      throws ReflectiveOperationException {
    List<String> kinds = new ArrayList<>();
    List<String> remaining = tokens;
    while (!remaining.isEmpty()) {
      CompilerSettings.Step step = step(compiler, remaining);
      List<String> consumed = remaining.subList(0, remaining.size() - step.rest.size());
      for (boolean ignored : ignoredBadOptions(compiler, consumed, step.warnings))
        kinds.add(ignored ? UNKNOWN : COMPILER);
      if (step.rest.isEmpty()) break;
      if (step.rejected > 0) kinds.addAll(Collections.nCopies(step.rejected, COMPILER));
      else kinds.add(step.rest.get(0).startsWith("-") ? UNKNOWN : INPUT);
      remaining = step.rest.subList(Math.max(step.rejected, 1), step.rest.size());
    }
    return kinds;
  }

  // A compiler can throw on an option it knows (Scala 2's -Ypatmat-exhaust-depth abc). The last
  // token of the shortest command line it throws on is such an option, or its value.
  private static CompilerSettings.Step step(CompilerSettings compiler, List<String> tokens)
      throws ReflectiveOperationException {
    try {
      return compiler.step(tokens);
    } catch (InvocationTargetException e) {
      if (!(e.getCause() instanceof Exception)) throw e;
      int last = 0;
      while (last < tokens.size() - 1 && !throwsOn(compiler, tokens.subList(0, last + 1))) last++;
      return new CompilerSettings.Step(
          tokens.subList(last, tokens.size()), 1, compiler.step(tokens.subList(0, last)).warnings);
    }
  }

  private static boolean throwsOn(CompilerSettings compiler, List<String> tokens)
      throws ReflectiveOperationException {
    try {
      compiler.step(tokens);
      return false;
    } catch (InvocationTargetException e) {
      return true;
    }
  }

  // a compiler that throws on its options doesn't print and exit
  private static boolean printsAndExits(CompilerSettings compiler, List<String> tokens)
      throws ReflectiveOperationException {
    try {
      return compiler.printsAndExits(tokens);
    } catch (InvocationTargetException e) {
      if (!(e.getCause() instanceof Exception)) throw e;
      return false;
    }
  }

  // Scala 3 empties the jar an output option names (-d x.jar) as soon as it reads the option: the
  // compiler is asked about a directory instead, with the same answer.
  private static String withoutJar(String token) {
    return token.replaceFirst("(?is)^(-[^:]*:|(?!-)).*\\.jar[/\\\\]*$", "$1.");
  }

  // Scala 3's "bad option '<x>' was ignored" names a token, not a position, and 3.3 accepts
  // -d -bogus: an occurrence counts only if processing the tokens up to it adds such a warning.
  private static boolean[] ignoredBadOptions(
      CompilerSettings compiler, List<String> consumed, List<String> warnings)
      throws ReflectiveOperationException {
    boolean[] out = new boolean[consumed.size()];
    Map<String, Integer> seen = new HashMap<>();
    for (int i = 0; i < consumed.size(); i++) {
      String token = consumed.get(i);
      if (!token.startsWith("-") || badOptionCount(token, warnings) == 0) continue;
      List<String> upToToken = new ArrayList<>(consumed.subList(0, i + 1));
      // an input: 3.3 to 3.7 can throw when they reach the end of the options (see step)
      upToToken.add("A.scala");
      int count = badOptionCount(token, compiler.step(upToToken).warnings);
      if (count > seen.getOrDefault(token, 0)) {
        out[i] = true;
        seen.put(token, count);
      }
    }
    return out;
  }

  private static int badOptionCount(String token, List<String> warnings) {
    String needle = "bad option '" + token + "'";
    int n = 0;
    for (String w : warnings) if (w.contains(needle)) n++;
    return n;
  }

  private static void print(String mode, List<String> words) {
    System.out.println(mode + " " + String.join(" ", words));
  }

  /** Answers one question, for the REPL instead of the compiler with {@code --repl}. */
  public static void main(String[] args) {
    boolean repl = args.length > 0 && args[0].equals("--repl");
    List<String> modeAndTokens = Arrays.asList(args).subList(repl ? 1 : 0, args.length);
    String mode = modeAndTokens.isEmpty() ? "" : modeAndTokens.get(0);
    if (!Arrays.asList("split", "info").contains(mode)) {
      System.err.println("Usage: Helper [--repl] split|info [tokens...]");
      System.exit(2);
    }
    List<String> tokens = new ArrayList<>(modeAndTokens.subList(1, modeAndTokens.size()));
    tokens.replaceAll(Helper::withoutJar);
    try {
      CompilerSettings compiler = CompilerSettings.load(repl);
      switch (mode) {
        case "split":
          print(mode, split(compiler, tokens));
          break;
        case "info":
          print(mode, Collections.singletonList("" + printsAndExits(compiler, tokens)));
          break;
      }
    } catch (Exception e) {
      e.printStackTrace();
      System.exit(1);
    }
  }
}
