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
const TOOLS: [Id; 4] = ["catalog-0", "catalog-1", "catalog-2", "catalog-3"];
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
    catalog: Vec<Info>,
    index: usize,
    query: String,
    online: String,
    custom: bool,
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
            catalog: vec![],
            index: 0,
            query: String::new(),
            online: String::new(),
            custom: false,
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
        let id = self.info().map(|v| v.id.clone()).unwrap_or_default();
        if id.is_empty() && !matches!(task, Task::Inspect) {
            return;
        }
        let dir = self.dir.clone();
        let (tx, rx) = mpsc::channel();
        self.error = None;
        self.pending = Some(rx);
        std::thread::spawn(move || {
            if tx.send(backend::execute(&dir, &id, task)).is_ok() {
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
        self.info().map(|i| i.state)
    }
    fn matches(&self) -> impl Iterator<Item = &Info> {
        let q = self.query.trim().to_lowercase();
        self.catalog.iter().filter(move |i| {
            [&i.id, &i.name, &i.route, &i.formats, &i.plugin, &i.runtime]
                .into_iter()
                .chain(&i.methods)
                .chain(&i.keywords)
                .any(|s| s.to_lowercase().contains(&q))
        })
    }
    fn info(&self) -> Option<&Info> {
        self.matches().nth(self.index)
    }
    fn set_catalog(&mut self, items: Vec<Info>) {
        let old = self.info().map(|i| i.id.clone());
        self.catalog = items;
        let pos = self.matches().position(|i| Some(&i.id) == old.as_ref());
        self.index = pos.unwrap_or(0);
        if pos.is_none() {
            self.reset_source();
        }
        if self.catalog.is_empty() {
            self.error = Some("此版 Bridge 暂无已适配插件".into());
        }
    }
    fn reset_source(&mut self) {
        self.online = self
            .info()
            .map(|i| i.official_site.clone())
            .unwrap_or_default();
        self.custom = false;
        self.local.clear();
        self.offline = false;
        self.error = None;
        self.picker = false;
    }
    fn header(&self) -> E {
        let mut items = Vec::new();
        if cfg!(target_os = "macos") {
            items.push(group("inset", "inset", vec![]));
        }
        items.extend([
            text("brand", "图像工具").class("brand"),
            text("section", "Fiji / ImageJ").class("muted"),
            space("drag").drag_region(true),
        ]);
        if let Some(info) = self.catalog.first() {
            items.push(text("java", format!("内置 Java {}", info.java)).class("ok"));
        }
        if self.confirm.is_none() {
            items.push(self.button("refresh", "刷新", "quiet"));
        }
        group("header", "row header", items).drag_region(true)
    }
    fn overview(&self, info: &Info) -> E {
        let (status, class) = match info.state {
            State::Absent => ("可获取 · 未安装", "accent"),
            State::Enabled => ("●  已启用 · 可使用", "ok"),
            State::Disabled => ("已安装 · 已停用", "muted"),
            State::Invalid => ("校验失败 · 不可使用", "danger"),
        };
        let mut lines = vec![
            group(
                "name-row",
                "row",
                vec![
                    text("title", &info.name).class("title"),
                    text("version", format!("v{}", info.version)).class("accent"),
                    space("fill"),
                    text("status", status).class(class),
                ],
            ),
            text(
                "description",
                format!(
                    "{}   ·   {}",
                    info.route
                        .rsplit_once('→')
                        .map_or(info.route.as_str(), |(path, _)| path.trim()),
                    short(&info.methods.join(" / "), 53)
                ),
            ),
            text("formats", &info.formats).class("muted"),
            text(
                "license",
                if info.plugin.is_empty() {
                    format!("{}   ·   {}   ·   自动适配", info.runtime, info.license)
                } else {
                    format!(
                        "{}  +  {}   ·   {}",
                        info.plugin, info.runtime, info.license
                    )
                },
            )
            .class("muted"),
        ];
        if info.state != State::Absent {
            let mut actions = vec![];
            if info.state == State::Enabled {
                actions.push(self.button("use", "返回 Images 使用", "primary"));
            }
            if info.state != State::Invalid {
                let (label, style) = if info.state == State::Enabled {
                    ("停用", "quiet")
                } else {
                    ("启用工具", "primary")
                };
                actions.push(self.button("toggle", label, style));
            }
            actions.extend([space("action-gap"), self.button("remove", "卸载…", "warn")]);
            lines.push(group("actions", "row", actions));
        }
        group("overview", "card", lines)
    }
    fn settings(&self, info: &Info) -> E {
        let mut rows = vec![];
        if info.state == State::Absent {
            let bundled = info.plugin.is_empty() && !self.offline && !self.custom;
            rows.push(group(
                "mode",
                "row",
                vec![
                    text("source-label", "获取方式").class("strong"),
                    space("source-fill"),
                    self.button(
                        "online",
                        if info.plugin.is_empty() {
                            "内置运行库"
                        } else {
                            "在线下载"
                        },
                        if self.offline { "quiet" } else { "selected" },
                    ),
                    self.button(
                        "offline",
                        "本地导入",
                        if self.offline { "selected" } else { "quiet" },
                    ),
                ],
            ));
            if self.offline || self.custom {
                let source = E::input("source", self.input())
                    .placeholder(if self.offline {
                        "选择原版 JAR，或输入目录 / Fiji.app 路径"
                    } else {
                        "自定义 HTTPS 更新站地址"
                    })
                    .disabled(self.pending.is_some());
                let pick = if self.offline {
                    self.button("browse", "选择 JAR…", "quiet")
                } else {
                    self.button("official", "恢复官方源", "quiet")
                };
                rows.push(group("input-row", "row", vec![source, pick]));
            } else {
                let host = info
                    .official_site
                    .trim_start_matches("https://")
                    .split('/')
                    .next()
                    .unwrap_or_default();
                rows.push(group(
                    "input-row",
                    "row",
                    vec![
                        text(
                            "verified-source",
                            if bundled {
                                "随插件安装  ·  无需联网".into()
                            } else {
                                format!("官方源  ·  {host}")
                            },
                        )
                        .class("ok"),
                        space("site-gap"),
                        self.button("custom", "自定义源…", "quiet"),
                    ],
                ));
            }
            rows.push(group(
                "review-row",
                "row",
                vec![
                    self.button(
                        "review",
                        if bundled {
                            "离线启用…"
                        } else if self.offline {
                            "检查并导入…"
                        } else {
                            "下载并安装…"
                        },
                        "primary",
                    ),
                    text(
                        "help",
                        if bundled {
                            "使用插件内置的 ImageJ 运行库。"
                        } else if self.offline {
                            "请选择原版 JAR 或 Fiji 目录。"
                        } else {
                            "确认后才下载所选扩展。"
                        },
                    )
                    .class("muted"),
                ],
            ));
        } else {
            let (message, class) = match info.state {
                State::Enabled => (format!("使用入口    {}", info.route), "ok"),
                State::Disabled => ("启用后才能在 Images 使用。".into(), "muted"),
                _ => ("文件缺失或损坏，请卸载后重新下载或导入。".into(), "danger"),
            };
            rows.push(text("route", message).class(class));
            if info.state != State::Invalid {
                rows.push(text("integrity", "SHA-256 校验通过 · 未验证发布者签名").class("muted"));
            }
            rows.push(text("storage", "扩展存储位置").class("accent"));
            rows.push(text("path", short(&info.directory, 68)).class("muted"));
        }
        group("settings", "card", rows)
    }
    fn review(&self, confirm: &Confirm) -> E {
        let (heading, content, yes) = match confirm {
            Confirm::Remove => (
                "卸载当前插件？",
                "将移除扩展和专用依赖。不会删除 Bridge 或修改图像。",
                "确认卸载",
            ),
            Confirm::Install(src, plan) => (
                "确认安装清单",
                plan.as_str(),
                if src.offline {
                    "导入并启用"
                } else {
                    "安装并启用"
                },
            ),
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
            if !self.catalog.is_empty() {
                let count = self.matches().count();
                let mut nav = vec![
                    E::input("search", &self.query)
                        .placeholder("搜索工具、用途或方法")
                        .disabled(self.pending.is_some()),
                    text("catalog-count", format!("{count} 项工具")).class("muted"),
                ];
                let page_start = self.index / TOOLS.len() * TOOLS.len();
                if count > TOOLS.len() {
                    nav.extend([
                        self.button("previous", "上一页", "quiet"),
                        self.button("next", "下一页", "quiet"),
                    ]);
                }
                body.push(group("catalog-nav", "row", nav));
                if count > 1 {
                    let choices = self
                        .matches()
                        .skip(page_start)
                        .zip(TOOLS)
                        .enumerate()
                        .map(|(slot, (item, id))| {
                            let mark = match item.state {
                                State::Enabled => "●  ",
                                State::Invalid => "!  ",
                                _ => "",
                            };
                            self.button(
                                id,
                                &format!("{mark}{}", short(&item.name, 12)),
                                if self.index == page_start + slot {
                                    "selected"
                                } else {
                                    "quiet"
                                },
                            )
                        })
                        .collect();
                    body.push(group("catalog-tools", "row", choices));
                }
                if let Some(info) = self.info() {
                    body.push(self.overview(info));
                    body.push(self.settings(info));
                } else {
                    body.push(
                        text("no-match", "找不到符合条件的工具，试试其他关键词").class("muted"),
                    );
                }
            } else {
                body.push(
                    text(
                        "waiting",
                        if self.pending.is_some() {
                            "正在检查内置运行时和适配目录…"
                        } else {
                            "未能加载适配目录，请检查 Bridge 安装包后刷新。"
                        },
                    )
                    .class("muted"),
                );
            }
        }
        let (note, class) = if self.pending.is_some() {
            ("正在处理，请稍候…".to_owned(), "accent")
        } else if let Some(msg) = &self.error {
            (short(msg, 48), "danger")
        } else {
            (
                "关窗后工具箱自动刷新；独立启动时请重新打开 Images。".to_owned(),
                "muted",
            )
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
            Action::Edit("search", s) => {
                self.query = s;
                self.index = 0;
                self.reset_source();
            }
            _ if self.info().is_none() => (),
            Action::Click("use") if self.state() == Some(State::Enabled) => {
                self.window = Some(WindowCommand::Close)
            }
            Action::Click(id) if TOOLS.contains(&id) => {
                let slot = TOOLS.iter().position(|&key| key == id).unwrap();
                let index = self.index / TOOLS.len() * TOOLS.len() + slot;
                if index != self.index && index < self.matches().count() {
                    self.index = index;
                    self.reset_source();
                }
            }
            Action::Click(id @ ("previous" | "next")) if self.matches().count() > TOOLS.len() => {
                let pages = self.matches().count().div_ceil(TOOLS.len());
                let page = self.index / TOOLS.len();
                self.index =
                    (page + if id == "previous" { pages - 1 } else { 1 }) % pages * TOOLS.len();
                self.reset_source();
            }
            Action::Click("custom") if !self.offline => self.custom = true,
            Action::Click("official") if !self.offline => {
                self.custom = false;
                if let Some(i) = self.info() {
                    self.online = i.official_site.clone();
                    self.error = None;
                }
            }
            Action::Click("online" | "offline") => {
                self.offline = matches!(a, Action::Click("offline"));
                self.error = None;
            }
            Action::Edit("source", s) => {
                if self.offline {
                    self.local = s;
                } else {
                    if self.custom {
                        self.online = s;
                    }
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
            Ok(Reply::Catalog(items)) => self.set_catalog(items),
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
            && self.offline
            && self.confirm.is_none()
            && self.pending.is_none()
            && let Some(file) = path
        {
            self.local = file.to_string_lossy().into_owned();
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
        match backend::execute(&m.dir, "", Task::Inspect) {
            Ok(Reply::Catalog(items)) => m.set_catalog(items),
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
    // AppKit chooses the activation policy before the application callback runs.
    #[cfg(target_os = "macos")]
    if std::env::var_os("LEEUWEN_MANAGER_HOSTED").is_some_and(|v| v == "1") {
        native::set_accessory_app(true);
    }
    native::run_app(|| {
        let mut m = Manager::new(package_dir());
        m.start(Task::Inspect);
        native::run("图像工具 · 管理扩展".into(), SIZE, runtime(m));
    });
}
#[cfg(test)]
mod tests;
