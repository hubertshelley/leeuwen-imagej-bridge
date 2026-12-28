use super::*;
use native::{Event, Point};
use std::time::{Duration, Instant};

fn sample(state: State) -> Manager {
    let mut m = Manager::new(PathBuf::new());
    m.catalog.push(Info {
        id:"fiji.auto_threshold".into(),name:"Fiji Auto Threshold".into(),version:"1.18.0".into(),route:"处理 → 阈值与分割 → Fiji · 自动阈值".into(),
        formats:"单帧 Gray8 / Gray16 · 最大 128 MiB · 支持预览与矩形 ROI".into(),license:"GPL-3.0-or-later".into(),official_site:"https://sites.imagej.net/Fiji/".into(),methods:vec!["Otsu".into(),"Triangle".into(),"Mean".into(),"Yen".into()],
        java: 17, state,keywords:vec!["大津法".into()],
        directory: "~/.leeuwen-images/plugins/plugin-data/leeuwen.imagej-bridge/extensions/fiji.auto_threshold/1.18.0".into(),
        plugin: "Auto_Threshold-1.18.0.jar".into(), runtime: "ij-1.54p.jar".into(),
    });
    m.reset_source();
    m
}
fn click(rt: &mut Runtime<Manager>, id: Id) {
    let n = rt
        .nodes()
        .iter()
        .find(|n| n.id == id)
        .unwrap_or_else(|| panic!("missing {id}"));
    let r = n.rect;
    let p = Point {
        x: r.origin.x + r.size.width * 0.5,
        y: r.origin.y + r.size.height * 0.5,
    };
    assert!(
        !n.disabled && n.clip_rect.is_none_or(|c| c.contains(p)),
        "{id} not clickable at {p:?}"
    );
    for e in [Event::Down(p), Event::Up(p)] {
        rt.event(e);
        rt.layout(SIZE);
    }
}
fn wait(rt: &mut Runtime<Manager>) {
    let now = Instant::now();
    while rt.component_mut().pending.is_some() {
        assert!(now.elapsed() < Duration::from_secs(15));
        rt.poll();
        std::thread::sleep(Duration::from_millis(5));
    }
    assert!(
        rt.component_mut().error.is_none(),
        "{:?}",
        rt.component_mut().error
    );
    rt.layout(SIZE);
}
#[test]
fn actions_and_layout() {
    for state in [
        State::Absent,
        State::Enabled,
        State::Disabled,
        State::Invalid,
    ] {
        let mut rt = runtime(sample(state));
        for size in [
            Size {
                width: 710.,
                height: 520.,
            },
            SIZE,
        ] {
            rt.layout(size);
            for n in rt.nodes() {
                let r = n.rect;
                assert!(
                    r.origin.x >= 0. && r.origin.x + r.size.width <= size.width + 1.,
                    "{} {r:?}",
                    n.id
                );
            }
            assert!(rt.is_drag_region(Point { x: 390., y: 20. }));
        }
    }
    let mut rt = runtime(sample(State::Absent));
    rt.layout(SIZE);
    assert_eq!(rt.component_mut().input(), "https://sites.imagej.net/Fiji/");
    assert!(!rt.nodes().iter().any(|n| n.id == "source"));
    click(&mut rt, "custom");
    rt.component_mut()
        .update(Action::Edit("source", String::new()));
    click(&mut rt, "review");
    assert!(rt.component_mut().error.is_some());
    click(&mut rt, "offline");
    click(&mut rt, "browse");
    assert!(matches!(
        rt.take_file_request(),
        Some(FileRequest::Open { id: "pick", .. })
    ));
    rt.file_picked("pick", Some(PathBuf::from("folder/plugin.jar")));
    assert_eq!(rt.component_mut().local, "folder/plugin.jar");
    click(&mut rt, "online");
    assert_eq!(rt.component_mut().input(), "");
    click(&mut rt, "official");
    assert_eq!(rt.component_mut().input(), "https://sites.imagej.net/Fiji/");
    assert!(rt.component_mut().pending.is_none());
    click(&mut rt, "done");
    assert!(matches!(
        rt.take_window_command(),
        Some(WindowCommand::Close)
    ));
}
#[test]
#[ignore = "requires built plugin and BRIDGE_OFFLINE fixture"]
fn real_backend_lifecycle() {
    let tmp = tempfile::tempdir().unwrap();
    let src = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../target/plugin");
    for f in [
        if cfg!(windows) {
            "bridge.exe"
        } else {
            "bridge"
        },
        "bridge.jar",
        "manifest.json",
    ] {
        std::fs::copy(src.join(f), tmp.path().join(f)).unwrap();
    }
    fn copy_bundle(src: &std::path::Path, dst: &std::path::Path) {
        std::fs::create_dir_all(dst).unwrap();
        for entry in std::fs::read_dir(src).unwrap() {
            let entry = entry.unwrap();
            let to = dst.join(entry.file_name());
            if entry.file_type().unwrap().is_dir() {
                copy_bundle(&entry.path(), &to);
            } else {
                std::fs::copy(entry.path(), to).unwrap();
            }
        }
    }
    for name in ["lib", "runtime"] {
        copy_bundle(&src.join(name), &tmp.path().join(name));
    }
    let mut rt = runtime(Manager::new(tmp.path().to_owned()));
    rt.layout(SIZE);
    click(&mut rt, "refresh");
    assert!(!rt.close_requested());
    wait(&mut rt);
    assert_eq!(rt.component_mut().catalog.len(), 4);
    click(&mut rt, "review");
    wait(&mut rt);
    assert!(
        matches!(&rt.component_mut().confirm,Some(Confirm::Install(src,plan)) if !src.offline && plan.contains("https://sites.imagej.net/Fiji/"))
    );
    rt.event(Event::Escape);
    rt.layout(SIZE);
    assert!(!tmp.path().join("plugin-data").exists());
    for term in [
        "平方根",
        "SQRT",
        "阴影",
        "翻转",
        "大津法",
        "no-such-adapter",
    ] {
        rt.component_mut()
            .update(Action::Edit("search", term.into()));
        rt.layout(SIZE);
        let m = rt.component_mut();
        if term == "no-such-adapter" {
            assert!(m.info().is_none());
            continue;
        }
        assert_eq!(m.matches().count(), 1);
        if term != "大津法" {
            assert!(m.input().starts_with("https://repo.maven.apache.org/"));
        }
    }
    rt.component_mut()
        .update(Action::Edit("search", "Otsu".into()));
    rt.layout(SIZE);
    click(&mut rt, "offline");
    rt.component_mut().update(Action::Edit(
        "source",
        std::env::var("BRIDGE_OFFLINE").unwrap(),
    ));
    rt.layout(SIZE);
    click(&mut rt, "review");
    wait(&mut rt);
    assert!(
        matches!(&rt.component_mut().confirm,Some(Confirm::Install(_,plan)) if plan.contains("GPL-3.0-or-later") && plan.contains("SHA-256"))
    );
    rt.event(Event::Escape);
    rt.layout(SIZE);
    assert!(!tmp.path().join("plugin-data").exists());
    click(&mut rt, "review");
    wait(&mut rt);
    let p = Point { x: 300., y: 260. };
    rt.event(Event::Wheel(p, -5000.));
    rt.layout(SIZE);
    click(&mut rt, "confirm");
    wait(&mut rt);
    assert_eq!(rt.component_mut().state(), Some(State::Enabled));
    click(&mut rt, "use");
    assert!(matches!(
        rt.take_window_command(),
        Some(WindowCommand::Close)
    ));
    click(&mut rt, "toggle");
    wait(&mut rt);
    assert_eq!(rt.component_mut().state(), Some(State::Disabled));
    assert!(!rt.nodes().iter().any(|n| n.id == "use"));
    click(&mut rt, "toggle");
    wait(&mut rt);
    assert_eq!(rt.component_mut().state(), Some(State::Enabled));
    click(&mut rt, "remove");
    click(&mut rt, "back");
    assert_eq!(rt.component_mut().state(), Some(State::Enabled));
    click(&mut rt, "remove");
    click(&mut rt, "confirm");
    wait(&mut rt);
    assert_eq!(rt.component_mut().state(), Some(State::Absent));
    assert!(rt.close_requested());
}
#[test]
#[ignore = "requires native GPU and MAKEPAD_HAL_BACKEND=offscreen"]
fn render() {
    let out = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../target");
    for (name, state) in [("empty", State::Absent), ("enabled", State::Enabled)] {
        let mut m = sample(state);
        let package = out.join("plugin");
        if package.join("bridge.jar").is_file() {
            let Reply::Catalog(mut rows) = backend::execute(&package, "", Task::Inspect).unwrap()
            else {
                panic!()
            };
            rows[0].state = state;
            m.set_catalog(rows);
        }
        let (w, h, p) = native::snapshot(SIZE, runtime(m)).unwrap();
        image::save_buffer(
            out.join(format!("hetu-manager-{name}.png")),
            &p,
            w,
            h,
            image::ColorType::Rgba8,
        )
        .unwrap();
    }
}

#[test]
fn switching_resets_source() {
    let mut m = sample(State::Absent);
    let mut extra = sample(State::Disabled).catalog.remove(0);
    extra.id = "other".into();
    extra.official_site = "https://example.org/".into();
    m.catalog.push(extra);
    for i in 2..5 {
        let mut item = sample(State::Enabled).catalog.remove(0);
        item.id = format!("example{i}");
        m.catalog.push(item);
    }
    let mut rt = runtime(m);
    rt.layout(SIZE);
    click(&mut rt, TOOLS[1]);
    assert_eq!(rt.component_mut().input(), "https://example.org/");
    assert!(!rt.nodes().iter().any(|n| matches!(n.id, "use" | "review")));
    click(&mut rt, "next");
    assert_eq!(rt.component_mut().info().unwrap().id, "example4");
    assert!(!rt.nodes().iter().any(|n| n.id == TOOLS[1]));
    click(&mut rt, "previous");
    click(&mut rt, TOOLS[0]);
    assert_eq!(rt.component_mut().state(), Some(State::Absent));
}
