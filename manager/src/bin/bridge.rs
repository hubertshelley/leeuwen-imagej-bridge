//! Native Windows entrypoint. Keep SDK stdin/stdout and wait for the actual child
//! so manager close and task cancellation still follow the host's process lifetime.
use std::{env, io, process::Command};
fn main() -> io::Result<()> {
    let exe = env::current_exe()?;
    let dir = exe
        .parent()
        .ok_or_else(|| io::Error::other("Missing plugin directory"))?;
    let args: Vec<_> = env::args_os().skip(1).collect();
    let mut child = if args.len() == 1 && args[0] == "--manage" {
        Command::new(dir.join("bridge-manager.exe"))
    } else {
        let mut java = Command::new(dir.join("runtime/bin/java.exe"));
        for var in [
            "JAVA_HOME",
            "JAVA_TOOL_OPTIONS",
            "JDK_JAVA_OPTIONS",
            "_JAVA_OPTIONS",
            "CLASSPATH",
        ] {
            java.env_remove(var);
        }
        java.args([
            "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8",
            "-Xmx768m",
            "-jar",
        ])
        .arg(dir.join("bridge.jar"))
        .args(args);
        java
    };
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        child.creation_flags(0x08000000);
    }
    let status = child.status()?;
    std::process::exit(status.code().unwrap_or(1));
}
