import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { mkdir, readdir, readFile, realpath, rename, rm, writeFile } from "node:fs/promises";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { zipSync } from "fflate";

const sourceDir = dirname(fileURLToPath(import.meta.url));
const outputDir = join(sourceDir, "dist");
const entryName = "main.js";
const archiveName = "simple.zip";

/** 通过 CLI 构建，子进程继承标准输入输出，避免 esbuild JS API 的管道依赖。 */
function runEsbuild() {
  const cli = join(sourceDir, "node_modules", "esbuild", "bin", "esbuild");
  const args = [
    "src/index.ts",
    "--bundle",
    "--platform=browser",
    "--format=esm",
    "--target=es2020",
    "--charset=utf8",
    "--external:@plugscape/sdk",
    "--legal-comments=none",
    `--outfile=dist/${entryName}`,
  ];
  // Windows 保留 Node 启动脚本。其他平台直接执行 CLI，支持原生二进制文件和带 shebang 的脚本。
  const onWindows = process.platform === "win32";
  const command = onWindows ? process.execPath : cli;
  const commandArgs = onWindows ? [cli, ...args] : args;
  return new Promise((resolve, reject) => {
    const child = spawn(command, commandArgs, { cwd: sourceDir, stdio: "inherit", windowsHide: true });
    child.once("error", reject);
    child.once("close", (code, signal) => {
      if (code === 0) resolve();
      else reject(new Error(`esbuild 构建失败（${signal ?? `退出码 ${code}`}）`));
    });
  });
}

/** 沿已安装的运行依赖读取许可，覆盖 node-html-parser 自己预打包的传递依赖。 */
async function readThirdPartyNotices() {
  const rootManifest = join(sourceDir, "package.json");
  const manifests = new Set([rootManifest]);
  const packages = [];
  for (const manifestFile of manifests) {
    const pkg = JSON.parse(await readFile(manifestFile, "utf8"));
    if (manifestFile !== rootManifest) packages.push({ pkg, directory: dirname(manifestFile) });

    const requireFromPackage = createRequire(manifestFile);
    for (const name of Object.keys(pkg.dependencies ?? {})) {
      if (name === "@plugscape/sdk") continue; // SDK 由宿主提供。
      const installedManifest = requireFromPackage.resolve.paths(name)
        ?.map((path) => join(path, name, "package.json"))
        .find(existsSync);
      if (!installedManifest) throw new Error(`找不到打包依赖 ${name} 的清单`);
      // 解析 pnpm 的链接，以实际安装路径去重，并从正确的包位置解析下一层依赖。
      manifests.add(await realpath(installedManifest));
    }
  }
  const notices = await Promise.all(packages.map(async ({ pkg, directory }) => {
    const files = (await readdir(directory, { withFileTypes: true }))
      .filter((file) => file.isFile() && /^(licen[cs]e|copying|notice)(?:[._-]|$)/i.test(file.name))
      .map((file) => file.name)
      .sort();
    const contents = await Promise.all(files.map(async (name) =>
      (await readFile(join(directory, name), "utf8")).trimEnd(),
    ));
    // boolbase 等依赖只在包清单声明许可证，保留原始声明和作者信息。
    if (contents.length === 0) {
      contents.push(`许可证 ${pkg.license}`);
      if (pkg.author) contents.push(`作者 ${typeof pkg.author === "string" ? pkg.author : pkg.author.name}`);
    }
    return `## ${pkg.name}@${pkg.version}\n\n${contents.join("\n\n")}`;
  }));
  return notices.sort();
}

const manifestBytes = await readFile(join(sourceDir, "plugin.json"));
const manifest = JSON.parse(manifestBytes.toString("utf8"));
if ((manifest.entry ?? "main.js") !== entryName) {
  throw new Error(`plugin.json 的入口应与构建产物 ${entryName} 一致`);
}

await mkdir(outputDir, { recursive: true });
await runEsbuild();
const notices = await readThirdPartyNotices();
const metadata = {
  "plugin.json": manifestBytes,
  LICENSE: await readFile(join(sourceDir, "..", "..", "LICENSE")),
  "THIRD_PARTY_NOTICES.md": Buffer.from(`# 第三方许可证\n\n${notices.join("\n\n")}\n`),
};
await Promise.all(Object.entries(metadata).map(([name, data]) => writeFile(join(outputDir, name), data)));

// 只打包当前构建的文件，清单、入口和许可证都放在 ZIP 根目录。
const entry = await readFile(join(outputDir, entryName));
const archive = zipSync({ ...metadata, [entryName]: entry }, {
  mtime: new Date(1980, 0, 1),
});

// ZIP 写完后再替换目标文件，避免安装器读到未写完的包。
const temporaryArchive = join(outputDir, `.${archiveName}.${process.pid}.tmp`);
try {
  await writeFile(temporaryArchive, archive);
  await rename(temporaryArchive, join(outputDir, archiveName));
} finally {
  await rm(temporaryArchive, { force: true });
}
console.log(`已生成 dist/${archiveName}（${archive.byteLength} 字节），插件版本 ${manifest.version}`);
