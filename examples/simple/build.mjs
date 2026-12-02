import { spawn } from "node:child_process";
import { mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";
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

const manifestBytes = await readFile(join(sourceDir, "plugin.json"));
const manifest = JSON.parse(manifestBytes.toString("utf8"));
if ((manifest.entry ?? "main.js") !== entryName) {
  throw new Error(`plugin.json 的入口应与构建产物 ${entryName} 一致`);
}

await mkdir(outputDir, { recursive: true });
await runEsbuild();

// 从实际打包的依赖读取完整许可，保留 Noble 的版权声明。
const notices = await Promise.all(["@noble/hashes", "@noble/ciphers"].map(async (name) => {
  const license = await readFile(join(sourceDir, "node_modules", name, "LICENSE"), "utf8");
  return `## ${name}\n\n${license.trimEnd()}`;
}));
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
