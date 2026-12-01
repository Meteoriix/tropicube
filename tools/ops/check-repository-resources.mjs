import { execFileSync, spawnSync } from "node:child_process";
import { mkdirSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { dirname, join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../../", import.meta.url));
const sync = process.argv.includes("--sync");
const modules = {
  "tropicube-core": "TropicubeCore",
  "tropicube-velocity": "TropicubeVelocity",
  "tropicube-lobby": "TropicubeLobby",
  "tropicube-sheepwars": "TropicubeSheepwars",
  "tropicube-fallenkingdoms": "TropicubeFallenKingdoms",
};
const dockerOverrides = new Set([
  "TropicubeVelocity/config.yml",
  "TropicubeLobby/config.yml",
  "TropicubeSheepwars/config.yml",
]);
const mirroredConfigs = new Set([
  "config.yml", "menus.yml", "tablists.yml", "scoreboards.yml", "missions.yml",
  "cosmetics.yml", "kit-mastery.yml", "season-rewards.yml",
]);
const errors = [];
for (const [module, plugin] of Object.entries(modules)) {
  const sources = join(root, module, "src/main/resources");
  const mirrors = join(root, "dockerfiles/configs", plugin);
  const files = readdirSync(sources, { recursive: true, withFileTypes: true })
    .filter(file => file.isFile() && file.name.endsWith(".yml"))
    .map(file => relative(sources, join(file.parentPath, file.name)).split(sep).join("/"))
    .filter(name => name.startsWith("languages/") || mirroredConfigs.has(name));
  for (const name of files) {
    if (dockerOverrides.has(plugin + "/" + name)) continue;
    const source = readFileSync(join(sources, name), "utf8").replaceAll("\r\n", "\n");
    const target = join(mirrors, name);
    if (sync) {
      mkdirSync(dirname(target), { recursive: true });
      writeFileSync(target, source);
    } else if (readFileSync(target, "utf8").replaceAll("\r\n", "\n") !== source) {
      errors.push("Docker mirror differs: " + plugin + "/" + name);
    }
  }
}

if (!sync) {
  const git = (...args) => execFileSync("git", args, { cwd: root });
  const regions = git("ls-files", "-z", "--", "dockerfiles/worlds/*.mca")
    .toString("utf8").split("\0").filter(Boolean);
  for (const region of regions) {
    const blob = git("show", ":" + region);
    if (!blob.length) {
      if (!/\/fallenkingdoms\/.*\/(entities|poi)\//.test(region)) errors.push("Empty region: " + region);
      continue;
    }
    const options = { cwd: root, input: blob };
    const pointer = spawnSync("git", ["lfs", "pointer", "--check", "--strict", "--stdin"], options);
    if (pointer.status !== 0) errors.push("Missing canonical Git LFS pointer: " + region);
  }
}
if (errors.length) {
  console.error(errors.join("\n"));
  process.exitCode = 1;
} else {
  console.log(sync ? "Docker resource mirrors synchronized." : "Docker mirrors and Git LFS pointers are valid.");
}
