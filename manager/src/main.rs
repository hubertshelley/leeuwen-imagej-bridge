mod backend;
use backend::{Info, Reply, Source, State, Task};
use hetu::native::{
    self, Action, Component, Element as E, FileRequest, Runtime, Size, Styles, WindowCommand,
};
use std::{
    path::PathBuf,
    sync::mpsc::{self, Receiver, TryRecvError},
};

const SIZE: Size = Size {
    width: 840.,
    height: 610.,
};
type Id = &'static str;
fn group(id: Id, class: Id, children: Vec<E>) -> E {
    E::container(id, children).class(class)
}
fn text(id: Id, value: impl Into<String>) -> E {
    E::text(id, value)
}
fn space(id: Id) -> E {
    group(id, "space", vec![])
}
fn short(s: &str, max: usize) -> String {
    if s.chars().count() <= max {
        return s.into();
    }
    let tail: String = s.chars().rev().take(max / 2).collect();
    format!(
        "{}…{}",
        s.chars().take(max / 2 - 1).collect::<String>(),
        tail.chars().rev().collect::<String>()
    )
}

enum Confirm {
    Install(Source, String),
    Remove,
}
struct Manager {
    dir: PathBuf,
    info: Option<Info>,
    online: String,
    local: String,
    offline: bool,
    confirm: Option<Confirm>,
    pending: Option<Receiver<Result<Reply, String>>>,
    error: Option<String>,
    picker: bool,
    window: Option<WindowCommand>,
}
impl Manager {
    fn new(dir: PathBuf) -> Self {
        Self {
            dir,
            info: None,
            online: String::new(),
            local: String::new(),
            offline: false,
            confirm: None,
            pending: None,
            error: None,
            picker: false,
            window: None,
        }
    }
    fn start(&mut self, task: Task) {
        if self.pending.is_some() {
            return;
        }
        let dir = self.dir.clone();
        let (tx, rx) = mpsc::channel();
        self.error = None;
        self.pending = Some(rx);
        std::thread::spawn(move || {
            if tx.send(backend::execute(&dir, task)).is_ok() {
                native::wake();
            }
        });
    }
    fn button(&self, id: Id, label: &str, class: Id) -> E {
        let busy = self.pending.is_some();
        E::button(id, label)
            .class(if busy { "busy" } else { class })
            .disabled(busy)
    }
    fn input(&self) -> &str {
        if self.offline {
            &self.local
        } else {
            &self.online
        }
    }
    fn state(&self) -> Option<State> {
        self.info.as_ref().map(|i| i.state)
    }
    fn header(&self) -> E {
        let mut items = Vec::new();
        if cfg!(target_os = "macos") {
            items.push(group("inset", "inset", vec![]));
        }
        items.extend([
            text("brand", "ImageJ Bridge").class("brand"),
            text("section", "扩展管理器").class("muted"),
            space("drag").drag_region(true),
        ]);
        if let Some(info) = &self.info {
            items.push(text("java", format!("Java {}", info.java)).class("ok"));
        }
        if self.confirm.is_none() {
            items.push(self.button("refresh", "刷新", "quiet"));
        }
        group("header", "row header", items).drag_region(true)
    }
    fn overview(&self) -> E {
        let (status, class) = match self.state() {
            Some(State::Absent) => ("未安装", "muted"),
            Some(State::Enabled) => ("●  已启用", "ok"),
            Some(State::Disabled) => ("已停用", "muted"),
            Some(State::Invalid) => ("校验失败", "danger"),
            None if self.error.is_some() => ("运行环境不可用", "danger"),
            None => ("正在检查…", "muted"),
        };
        let mut lines = vec![
            group(
                "name-row",
                "row",
                vec![
                    text("title", "Auto Threshold").class("title"),
                    text("version", "Fiji  /  1.18.0").class("accent"),
                    space("fill"),
                    text("status", status).class(class),
                ],
            ),
            text(
                "description",
                "自动阈值分割   ·   Otsu、Triangle、Mean、Yen",
            ),
            text(
                "formats",
                "单帧 Gray8 / Gray16，最大 128 MiB。支持预览和矩形选区。",
            )
            .class("muted"),
            text(
                "license",
                "依赖 ImageJ 1.54p    /    插件许可 GPL-3.0-or-later    /    分发许可待复核",
            )
            .class("muted"),
        ];
        if let Some(state) = self.state().filter(|s| *s != State::Absent) {
            let mut actions = vec![];
            if state != State::Invalid {
                actions.push(self.button(
                    "toggle",
                    if state == State::Enabled {
                        "停用"
                    } else {
                        "启用"
                    },
                    "primary",
                ));
            }
            actions.push(self.button("remove", "卸载…", "warn"));
            lines.push(group("actions", "row", actions));
        }
        group("overview", "card", lines)
    }
    fn settings(&self, info: &Info) -> E {
        let mut rows = vec![];
        if info.state == State::Absent {
            rows.push(group(
                "mode",
                "row",
                vec![
                    text("source-label", "安装来源").class("strong"),
                    space("source-fill"),
                    self.button(
                        "online",
                        "HTTPS 更新站",
                        if self.offline { "quiet" } else { "selected" },
                    ),
                    self.button(
                        "offline",
                        "离线目录",
                        if self.offline { "selected" } else { "quiet" },
                    ),
                ],
            ));
            let mut line = vec![
                E::input("source", self.input())
                    .placeholder(if self.offline {
                        "输入包含插件和依赖的目录，或选择其中一个 JAR"
                    } else {
                        "输入 HTTPS 更新站地址"
                    })
                    .disabled(self.pending.is_some()),
            ];
            if self.offline {
                line.push(self.button("browse", "选择 JAR…", "quiet"));
            }
            rows.push(group("input-row", "row", line));
            rows.push(group(
                "review-row",
                "row",
                vec![
                    self.button("review", "检查并安装…", "primary"),
                    text("help", "确认安装清单前不会下载或写入扩展。").class("muted"),
                ],
            ));
        } else {
            let valid = info.state != State::Invalid;
            rows.push(
                text(
                    "integrity",
                    if valid {
                        "SHA-256 校验通过    ·    发布者签名未验证"
                    } else {
                        "扩展文件缺失或损坏，请卸载后重新安装。"
                    },
                )
                .class(if valid { "ok" } else { "danger" }),
            );
            rows.push(text("plugin", format!("插件文件      {}", info.plugin)));
            rows.push(text("runtime", format!("运行依赖      {}", info.runtime)));
            rows.push(
                text(
                    "route",
                    if info.state == State::Enabled {
                        "工作台入口    处理 → 阈值与分割 → Fiji · 自动阈值"
                    } else {
                        "命令未发布到工作台"
                    },
                )
                .class("muted"),
            );
        }
        rows.push(text("storage", "扩展存储位置").class("accent"));
        rows.push(text("path", short(&info.directory, 76)).class("muted"));
        group("settings", "card", rows)
    }
    fn review(&self, confirm: &Confirm) -> E {
        let (heading, content, yes) = match confirm {
            Confirm::Remove => (
                "卸载 Auto Threshold？",
                "将移除扩展和专用依赖。不会删除 Bridge 或修改图像。",
                "确认卸载",
            ),
            Confirm::Install(_, plan) => ("确认安装清单", plan.as_str(), "安装并启用"),
        };
        let mut rows = vec![text("heading", heading).class("title")];
        // Each line uses a stable widget ID. Never allow a truncated review to be confirmed.
        let ids = [
            "l0", "l1", "l2", "l3", "l4", "l5", "l6", "l7", "l8", "l9", "l10", "l11", "l12", "l13",
            "l14", "l15", "l16", "l17", "l18", "l19", "l20", "l21", "l22", "l23", "l24", "l25",
            "l26", "l27", "l28", "l29", "l30", "l31",
        ];
        let mut ids = ids.into_iter();
        for line in content.lines().filter(|v| !v.is_empty()) {
            for chunk in line.chars().collect::<Vec<_>>().chunks(52) {
                let Some(id) = ids.next() else {
                    return group(
                        "review",
                        "card",
                        vec![
                            text("too-long", "安装清单过长，请缩短路径后重试。").class("danger"),
                            self.button("back", "返回", "quiet"),
                        ],
                    );
                };
                rows.push(text(id, chunk.iter().collect::<String>()).class("detail"));
            }
        }
        rows.push(group(
            "decide",
            "row",
            vec![
                self.button("back", "取消", "quiet"),
                self.button(
                    "confirm",
                    yes,
                    if matches!(confirm, Confirm::Remove) {
                        "warn"
                    } else {
                        "primary"
                    },
                ),
            ],
        ));
        group("review", "card", rows)
    }
}

impl Component for Manager {
    fn view(&self) -> E {
        let mut body = vec![];
        if let Some(c) = &self.confirm {
            body.push(self.review(c));
        } else {
            body.push(self.overview());
            if let Some(info) = &self.info {
                body.push(self.settings(info));
            }
        }
        let (note, class) = if self.pending.is_some() {
            ("正在处理，请稍候…".to_owned(), "accent")
        } else if let Some(msg) = &self.error {
            (short(msg, 48), "danger")
        } else {
            ("从工作台打开时，关窗后自动刷新命令。".to_owned(), "muted")
        };
        group(
            "root",
            "app",
            vec![
                self.header(),
                group("body", "body", body).scrollable(true),
                group(
                    "footer",
                    "row footer",
                    vec![
                        text("notice", note).class(class),
                        space("footer-fill"),
                        self.button("done", "完成", "quiet"),
                    ],
                ),
            ],
        )
    }
    fn update(&mut self, a: Action) {
        if self.pending.is_some() {
            return;
        }
        match a {
            Action::Click("done") => self.window = Some(WindowCommand::Close),
            Action::Click("back") | Action::Cancel => {
                self.confirm = None;
                self.error = None;
            }
            Action::Click("confirm") => match self.confirm.take() {
                Some(Confirm::Install(src, _)) => self.start(Task::Install(src)),
                Some(Confirm::Remove) => self.start(Task::Remove),
                None => (),
            },
            _ if self.confirm.is_some() => (),
            Action::Click("refresh") => self.start(Task::Inspect),
            Action::Click("online" | "offline") => {
                self.offline = matches!(a, Action::Click("offline"));
                self.error = None;
            }
            Action::Edit("source", s) => {
                if self.offline {
                    self.local = s;
                } else {
                    self.online = s;
                }
                self.error = None;
            }
            Action::Click("browse") => self.picker = true,
            Action::Click("review") | Action::Submit("source") => {
                let value = self.input().trim().to_owned();
                if value.is_empty() {
                    self.error = Some("请填写更新站或选择离线目录。".into());
                    return;
                }
                self.start(Task::Review(Source {
                    offline: self.offline,
                    value,
                }));
            }
            Action::Click("toggle") => match self.state() {
                Some(State::Enabled) => self.start(Task::Disable),
                Some(State::Disabled) => self.start(Task::Enable),
                _ => (),
            },
            Action::Click("remove") => self.confirm = Some(Confirm::Remove),
            _ => (),
        }
    }
    fn poll(&mut self) -> bool {
        let Some(rx) = &self.pending else {
            return false;
        };
        let result = match rx.try_recv() {
            Ok(res) => res,
            Err(TryRecvError::Empty) => return false,
            Err(TryRecvError::Disconnected) => Err("管理任务意外中断".into()),
        };
        self.pending = None;
        match result {
            Ok(Reply::Info(info)) => self.info = Some(info),
            Ok(Reply::Review(src, plan)) => self.confirm = Some(Confirm::Install(src, plan)),
            Err(err) => self.error = Some(err),
        }
        true
    }
    fn take_file_request(&mut self) -> Option<FileRequest> {
        std::mem::take(&mut self.picker).then_some(FileRequest::Open {
            id: "pick",
            title: "选择离线目录中的一个 JAR",
            filter_name: "Java 归档",
            extensions: &["jar"],
        })
    }
    fn file_picked(&mut self, id: Id, path: Option<PathBuf>) {
        if id == "pick"
            && let Some(file) = path
            && let Some(parent) = file.parent()
        {
            self.local = parent.to_string_lossy().into_owned();
            self.error = None;
        }
    }
    fn close_requested(&mut self) -> bool {
        self.pending.is_none()
    }
    fn take_window_command(&mut self) -> Option<WindowCommand> {
        self.window.take()
    }
    fn caption_center_y(&self) -> Option<f32> {
        cfg!(target_os = "macos").then_some(24.)
    }
}
fn runtime(m: Manager) -> Runtime<Manager> {
    Runtime::new(
        m,
        Styles::new(include_str!("style.css")).expect("Bridge CSS"),
    )
}
fn package_dir() -> PathBuf {
    std::env::current_exe()
        .expect("manager path")
        .parent()
        .unwrap()
        .to_owned()
}
fn main() {
    if std::env::var("HETU_HEADLESS").as_deref() == Ok("1") {
        let mut m = Manager::new(package_dir());
        match backend::execute(&m.dir, Task::Inspect) {
            Ok(Reply::Info(info)) => m.info = Some(info),
            Err(e) => m.error = Some(e),
            _ => unreachable!(),
        }
        let mut rt = runtime(m);
        rt.layout(SIZE);
        println!(
            "Hetu Bridge manager: {} nodes; {:?}",
            rt.nodes().len(),
            rt.component_mut().state()
        );
        return;
    }
    native::run_app(|| {
        let mut m = Manager::new(package_dir());
        m.start(Task::Inspect);
        native::run("ImageJ Bridge · 扩展管理器".into(), SIZE, runtime(m));
    });
}
#[cfg(test)]
mod tests;
