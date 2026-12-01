package fr.tropicube.tools.languages;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Copies validated translations to running Tropicube containers and reloads them through local RCON. */
final class LiveLanguageDeployment {
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(30);
    private static final int RELOAD_WAIT_SECONDS = 20;
    private static final int MAX_OUTPUT_CHARACTERS = 16_384;

    private final Path repository;
    private final CommandRunner runner;
    private final String dockerCommand;

    LiveLanguageDeployment(Path repository) {
        this(repository, new ProcessCommandRunner(),
                System.getenv().getOrDefault("TROPICUBE_DOCKER_COMMAND", "docker"));
    }

    LiveLanguageDeployment(Path repository, CommandRunner runner, String dockerCommand) {
        this.repository = repository.toAbsolutePath().normalize();
        this.runner = runner;
        this.dockerCommand = dockerCommand;
    }

    LiveStatus status() {
        CommandResult result = run(List.of(dockerCommand, "version", "--format", "{{.Server.Version}}"));
        return new LiveStatus(result.success(), result.success()
                ? "Docker disponible"
                : "Docker indisponible : " + result.summary());
    }

    LiveResult deploy(LanguageFiles.LanguageSet set) {
        return deploy(List.of(set), List.of(), Set.of());
    }

    /** Stages the complete revision on each target before requesting one server reload. */
    LiveResult deploy(List<LanguageFiles.LanguageSet> sets, List<UiFiles.UiSnapshot> manifests, Set<String> only) {
        LiveStatus status = status();
        if (!status.available()) return new LiveResult(false, 0, List.of(), List.of(status.message()));

        var staged = new java.util.LinkedHashMap<Target, List<DeploymentFile>>();
        for (var set : sets) {
            Target target = Target.forSet(set.id());
            if (target == null) throw new IllegalArgumentException("Module de langues non déployable : " + set.id());
            var targetFiles = staged.computeIfAbsent(target, ignored -> new ArrayList<>());
            for (String language : LanguageFiles.LANGUAGES) {
                String filename = language + ".yml";
                targetFiles.add(new DeploymentFile(resolve(set.sourceDirectory()).resolve(filename),
                        target.directory(), filename));
            }
        }
        for (var manifest : manifests) {
            String directory = switch (manifest.module()) {
                case "tropicube-core" -> "/data/plugins/TropicubeCore";
                case "tropicube-lobby" -> "/data/plugins/TropicubeLobby";
                case "tropicube-sheepwars" -> "/data/plugins/TropicubeSheepwars";
                case "tropicube-fallenkingdoms" -> "/data/plugins/TropicubeFallenKingdoms";
                default -> throw new IllegalArgumentException("Module UI non déployable : " + manifest.module());
            };
            staged.computeIfAbsent(Target.forSet("tropicube-core"), ignored -> new ArrayList<>())
                    .add(new DeploymentFile(resolve(manifest.sourcePath()), directory, manifest.type() + ".yml"));
        }

        List<String> updated = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        Set<String> failed = new java.util.LinkedHashSet<>(only);
        boolean listingFailed = false;
        for (var entry : staged.entrySet()) {
            Target target = entry.getKey();
            CommandResult listed = run(target.listCommand(dockerCommand));
            if (!listed.success()) {
                errors.add("Impossible de lister les conteneurs : " + listed.summary());
                listingFailed = true;
                continue;
            }
            List<String> containers = listed.output().lines().map(String::trim)
                    .filter(name -> !name.isEmpty() && (only.isEmpty() || only.contains(name))).distinct().toList();
            if (containers.isEmpty() && only.isEmpty()) {
                errors.add("Aucun conteneur actif pour " + target.directory());
                listingFailed = true;
            }
            for (String container : containers) {
                try {
                    synchronize(container, target, entry.getValue());
                    updated.add(container);
                    failed.remove(container);
                } catch (IllegalStateException failure) {
                    errors.add(container + " : " + failure.getMessage());
                    failed.add(container);
                }
            }
        }
        only.stream().filter(container -> failed.contains(container) && errors.stream().noneMatch(
                error -> error.startsWith(container + " :"))).forEach(
                container -> errors.add(container + " : conteneur indisponible"));
        return new LiveResult(true, updated.size(), List.copyOf(updated), List.copyOf(errors),
                listingFailed ? Set.of() : Set.copyOf(failed));
    }

    private record DeploymentFile(Path source, String directory, String filename) {
        String destination() {
            return directory + "/" + filename;
        }
    }

    private void synchronize(String container, Target target, List<DeploymentFile> files) {
        String token = UUID.randomUUID().toString().replace("-", "");
        String prefix = "/tmp/tropicube-language-editor-" + token;
        String completionFile = target.completionFile(token);
        try {
            remove(container, completionFile);
            StringBuilder install = new StringBuilder("set -eu; ");
            StringBuilder replace = new StringBuilder();
            for (int index = 0; index < files.size(); index++) {
                DeploymentFile file = files.get(index);
                String temporary = prefix + "-" + index + ".yml";
                requireSuccess(run(List.of(dockerCommand, "cp", file.source().toString(),
                        container + ":" + temporary)), "copie de " + file.filename());
                install.append("mkdir -p '").append(file.directory()).append("'; cp '")
                        .append(temporary).append("' '").append(file.destination()).append(".next'; ");
                replace.append("mv '").append(file.destination()).append(".next' '")
                        .append(file.destination()).append("'; ");
            }
            requireSuccess(run(List.of(dockerCommand, "exec", container, "sh", "-c",
                    install.append(replace).toString())), "installation des langues et interfaces");
            requireSuccess(run(List.of(dockerCommand, "exec", container, "rcon-cli",
                    "languageeditorreload " + token)), "rechargement en jeu");
            awaitReload(container, completionFile);
        } finally {
            run(List.of(dockerCommand, "exec", container, "sh", "-c", "rm -f " + prefix + "-*.yml"));
            remove(container, completionFile);
        }
    }

    private void awaitReload(String container, String completionFile) {
        String script = "i=0; while [ ! -f '" + completionFile + "' ] && [ \"$i\" -lt "
                + RELOAD_WAIT_SECONDS + " ]; do i=$((i+1)); sleep 1; done; "
                + "[ -f '" + completionFile + "' ] || { echo 'délai de rechargement dépassé'; exit 124; }; "
                + "cat '" + completionFile + "'";
        CommandResult result = run(List.of(dockerCommand, "exec", container, "sh", "-c", script));
        requireSuccess(result, "confirmation du rechargement");
        String status = result.output() == null ? "" : result.output().strip();
        if (status.equals("ok")) return;
        if (status.startsWith("error:")) {
            String message;
            try {
                message = new String(Base64.getDecoder().decode(status.substring("error:".length())),
                        StandardCharsets.UTF_8);
            } catch (IllegalArgumentException invalidStatus) {
                throw new IllegalStateException("confirmation de rechargement invalide");
            }
            throw new IllegalStateException("rechargement refusé : " + message);
        }
        throw new IllegalStateException("confirmation de rechargement invalide : " + result.summary());
    }

    private void remove(String container, String path) {
        run(List.of(dockerCommand, "exec", container, "rm", "-f", path));
    }

    private Path resolve(String relative) {
        Path resolved = repository.resolve(relative).normalize();
        if (!resolved.startsWith(repository)) throw new IllegalArgumentException("Chemin de langues hors dépôt");
        return resolved;
    }

    private CommandResult run(List<String> command) {
        try {
            return runner.run(command, repository, COMMAND_TIMEOUT);
        } catch (IOException exception) {
            return new CommandResult(-1, exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new CommandResult(-1, "commande interrompue");
        }
    }

    private static void requireSuccess(CommandResult result, String operation) {
        if (!result.success()) throw new IllegalStateException(operation + " impossible : " + result.summary());
    }

    record LiveStatus(boolean available, String message) {}
    record LiveResult(boolean available, int updatedContainers, List<String> containers, List<String> errors,
                      Set<String> failedContainers) {
        LiveResult(boolean available, int updatedContainers, List<String> containers, List<String> errors) {
            this(available, updatedContainers, containers, errors, Set.of());
        }
    }

    private record Target(String directory, String completionDirectory, List<String> filters) {
        static Target forSet(String id) {
            return switch (id) {
                case "tropicube-core" -> new Target("/data/plugins/TropicubeCore/languages",
                        "/data/plugins/TropicubeCore",
                        List.of("--filter", "label=fr.tropicube.dynamic=true", "--filter", "name=^/tropicube-"));
                case "tropicube-velocity" -> new Target("/server/plugins/tropicube-velocity/languages",
                        "/server/plugins/tropicube-velocity",
                        List.of("--filter", "name=^/tropicube-velocity$"));
                default -> null;
            };
        }

        List<String> listCommand(String dockerCommand) {
            List<String> command = new ArrayList<>(List.of(dockerCommand, "ps"));
            command.addAll(filters);
            command.addAll(List.of("--format", "{{.Names}}"));
            return command;
        }

        String completionFile(String token) {
            return completionDirectory + "/.language-editor-reload-" + token + ".status";
        }
    }

    interface CommandRunner {
        CommandResult run(List<String> command, Path workingDirectory, Duration timeout)
                throws IOException, InterruptedException;
    }

    record CommandResult(int exitCode, String output) {
        boolean success() { return exitCode == 0; }
        String summary() {
            String normalized = output == null ? "" : output.strip().replaceAll("\\s+", " ");
            if (normalized.length() > MAX_OUTPUT_CHARACTERS) normalized = normalized.substring(0, MAX_OUTPUT_CHARACTERS);
            return normalized.isEmpty() ? "code " + exitCode : normalized;
        }
    }

    private static final class ProcessCommandRunner implements CommandRunner {
        @Override
        public CommandResult run(List<String> command, Path workingDirectory, Duration timeout)
                throws IOException, InterruptedException {
            Process process = new ProcessBuilder(command).directory(workingDirectory.toFile())
                    .redirectErrorStream(true).start();
            boolean completed = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!completed) {
                process.destroyForcibly();
                process.waitFor();
                return new CommandResult(-1, "délai de " + timeout.toSeconds() + " s dépassé");
            }
            byte[] bytes = process.getInputStream().readNBytes(MAX_OUTPUT_CHARACTERS * 4);
            return new CommandResult(process.exitValue(), new String(bytes, StandardCharsets.UTF_8));
        }
    }
}
