use serde::Deserialize;
use std::{
    path::Path,
    process::{Command, Stdio},
};

const KEY: &str = "fiji.auto_threshold";

#[derive(Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "UPPERCASE")]
pub enum State {
    Absent,
    Disabled,
    Enabled,
    Invalid,
}

#[derive(Deserialize, Debug)]
pub struct Info {
    pub java: u32,
    pub state: State,
    pub directory: String,
    pub plugin: String,
    pub runtime: String,
}

#[derive(Debug, Clone)]
pub struct Source {
    pub offline: bool,
    pub value: String,
}
impl Source {
    fn args(&self) -> [&str; 2] {
        [
            if self.offline { "--offline" } else { "--site" },
            &self.value,
        ]
    }
}

pub enum Task {
    Inspect,
    Review(Source),
    Install(Source),
    Enable,
    Disable,
    Remove,
}
pub enum Reply {
    Info(Info),
    Review(Source, String),
}

// Only the Bridge backend validates sources and writes the extension store. This UI
// never opens a plugin JAR, edits a manifest or imports the Images SDK host.
pub fn execute(dir: &Path, task: Task) -> Result<Reply, String> {
    let call = |args: &[&str]| -> Result<String, String> {
        let java = std::env::var_os("JAVA_HOME")
            .filter(|v| !v.is_empty())
            .map(|p| {
                Path::new(&p)
                    .join("bin")
                    .join(if cfg!(windows) { "java.exe" } else { "java" })
            })
            .unwrap_or_else(|| "java".into());
        let result = Command::new(java)
            .args(["-Djava.awt.headless=true", "-Xmx768m", "-jar"])
            .arg(dir.join("bridge.jar"))
            .args(args)
            .stdin(Stdio::null())
            .output()
            .map_err(|_| "未能启动 Java，请检查 Java 17+ 和 JAVA_HOME。".to_owned())?;
        if !result.status.success() {
            let diagnostic = String::from_utf8_lossy(&result.stderr);
            return Err(diagnostic
                .lines()
                .find_map(|v| v.strip_prefix("Bridge: "))
                .unwrap_or("无法运行 Bridge，请检查 Java 17+ 和安装包。 ")
                .to_owned());
        }
        String::from_utf8(result.stdout).map_err(|_| "Bridge 返回的内容不是 UTF-8".into())
    };
    match task {
        Task::Inspect => (),
        Task::Review(source) => {
            let [mode, value] = source.args();
            let text = call(&["plan", KEY, mode, value])?;
            if text.trim().is_empty() {
                return Err("未收到安装清单".into());
            }
            return Ok(Reply::Review(source, text));
        }
        Task::Install(source) => {
            let [mode, value] = source.args();
            call(&["install", KEY, mode, value, "--confirm"])?;
        }
        Task::Enable => {
            call(&["enable", KEY, "--confirm"])?;
        }
        Task::Disable => {
            call(&["disable", KEY, "--confirm"])?;
        }
        Task::Remove => {
            call(&["remove", KEY, "--confirm"])?;
        }
    }
    serde_json::from_str(&call(&["--manager-state"])?)
        .map(Reply::Info)
        .map_err(|_| "无法读取扩展状态，请核对 Bridge 版本。".into())
}
