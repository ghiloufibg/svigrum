package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.memory.Embedder;
import io.github.ghiloufibg.svigrum.memory.Memories;
import io.github.ghiloufibg.svigrum.memory.Memory;
import io.github.ghiloufibg.svigrum.memory.MemoryFile;
import io.github.ghiloufibg.svigrum.memory.Project;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "memory",
    description = "Shows, exports or deletes what the model saved with --memory.",
    mixinStandardHelpOptions = true,
    subcommands = {
      MemoryCommand.ListMemories.class,
      MemoryCommand.Export.class,
      MemoryCommand.Delete.class
    })
final class MemoryCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Override
  public Integer call() {
    throw new SvigrumConfigException("Choose what to do: svigrum memory list, export or delete");
  }

  static final class Scope {
    @Option(names = "--project", description = "Folder of the project (default: this one).")
    private Path project;

    @Option(names = "--all", description = "All projects.")
    private boolean isAll;

    /** The files of the chosen projects, by their names. */
    private Map<String, MemoryFile> files(final MemoryCommand command) {
      final Memories memories =
          new Memories(command.parent.settings().home(), Optional.empty(), Embedder.NONE);
      if (isAll) {
        return memories.all();
      }
      final Project chosen = Project.of(project == null ? Path.of("") : project);
      return Map.of(chosen.key(), memories.of(chosen));
    }
  }

  @Command(
      name = "list",
      description = "Shows what is saved, newest first.",
      mixinStandardHelpOptions = true)
  static final class ListMemories implements Callable<Integer> {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @ParentCommand private MemoryCommand parent;
    @Mixin private Scope scope;

    @Override
    public Integer call() {
      boolean isEmpty = true;
      for (final Map.Entry<String, MemoryFile> file : scope.files(parent).entrySet()) {
        final List<Memory> memories = file.getValue().all().reversed();
        if (memories.isEmpty()) {
          continue;
        }
        isEmpty = false;
        System.out.println(file.getKey());
        for (final Memory memory : memories) {
          System.out.println(
              "  "
                  + memory.id()
                  + "  "
                  + memory.time().atZone(ZoneId.systemDefault()).format(TIME)
                  + "  "
                  // A model wrote this: it must not control the terminal.
                  + memory.text().replaceAll("\\p{Cntrl}+", " "));
        }
      }
      if (isEmpty) {
        System.out.println("Nothing is saved" + (scope.isAll ? "" : " for this project"));
      }
      return 0;
    }
  }

  @Command(
      name = "export",
      description = "Prints what is saved as JSON.",
      mixinStandardHelpOptions = true)
  static final class Export implements Callable<Integer> {
    @ParentCommand private MemoryCommand parent;
    @Mixin private Scope scope;

    @Override
    public Integer call() {
      final Map<String, Json> projects = new LinkedHashMap<>();
      scope
          .files(parent)
          .forEach(
              (name, file) ->
                  projects.put(
                      name,
                      new Json.Arr(
                          file.all().stream().map(memory -> (Json) memory.toJson()).toList())));
      System.out.println(JsonWriter.pretty(new Json.Obj(projects)));
      return 0;
    }
  }

  @Command(
      name = "delete",
      description = "Deletes memories for good.",
      mixinStandardHelpOptions = true)
  static final class Delete implements Callable<Integer> {
    @ParentCommand private MemoryCommand parent;
    @Mixin private Scope scope;

    @Option(names = "--everything", description = "Everything about the project.")
    private boolean isEverything;

    @Parameters(paramLabel = "ID", description = "What to delete, as shown by list.")
    private List<String> ids = List.of();

    @Override
    public Integer call() {
      if (isEverything == !ids.isEmpty()) {
        throw new SvigrumConfigException("Name the IDs to delete, or use --everything");
      }
      final Map<String, MemoryFile> files = scope.files(parent);
      if (isEverything) {
        final int count = files.values().stream().mapToInt(file -> file.all().size()).sum();
        files.values().forEach(MemoryFile::clear);
        System.out.println("Deleted " + count);
        return 0;
      }
      int missing = 0;
      for (final String id : ids) {
        final boolean isDeleted =
            files.values().stream().filter(file -> file.delete(id)).count() > 0;
        System.out.println(id + (isDeleted ? " deleted" : " not found"));
        missing += isDeleted ? 0 : 1;
      }
      return missing == 0 ? 0 : 1;
    }
  }
}
