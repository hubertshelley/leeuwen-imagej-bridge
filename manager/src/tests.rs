use super::*;
use native::{Event, Point};
use std::time::{Duration, Instant};

fn sample(state: State) -> Manager {
    let mut m = Manager::new(PathBuf::new());
    m.info = Some(Info {
        java: 17, state,
        directory: "~/.leeuwen-images/plugins/provider-data/leeuwen.imagej-bridge/extensions/fiji.auto_threshold/1.18.0".into(),
        plugin: "Auto_Threshold-1.18.0.jar".into(), runtime: "ij-1.54p.jar".into(),
    });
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
    click(&mut rt, "review");
    assert!(rt.component_mut().error.is_some());
    click(&mut rt, "offline");
    click(&mut rt, "browse");
    assert!(matches!(
        rt.take_file_request(),
        Some(FileRequest::Open { id: "pick", .. })
    ));
    rt.file_picked("pick", Some(PathBuf::from("folder/plugin.jar")));
    assert_eq!(rt.component_mut().local, "folder");
    click(&mut rt, "online");
    assert_eq!(rt.component_mut().input(), "");
    click(&mut rt, "done");
    assert!(matches!(
        rt.take_window_command(),
        Some(WindowCommand::Close)
    ));
}
#[test]
#[ignore = "requires built provider and BRIDGE_OFFLINE fixture"]
fn real_backend_lifecycle() {
    let tmp = tempfile::tempdir().unwrap();
    let src = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../target/plugin");
    for f in ["bridge.jar", "manifest.json"] {
        std::fs::copy(src.join(f), tmp.path().join(f)).unwrap();
    }
    let mut rt = runtime(Manager::new(tmp.path().to_owned()));
    rt.layout(SIZE);
    click(&mut rt, "refresh");
    assert!(!rt.close_requested());
    wait(&mut rt);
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
    assert!(!tmp.path().join("provider-data").exists());
    click(&mut rt, "review");
    wait(&mut rt);
    let p = Point { x: 300., y: 260. };
    rt.event(Event::Wheel(p, -5000.));
    rt.layout(SIZE);
    click(&mut rt, "confirm");
    wait(&mut rt);
    assert_eq!(rt.component_mut().state(), Some(State::Enabled));
    click(&mut rt, "toggle");
    wait(&mut rt);
    assert_eq!(rt.component_mut().state(), Some(State::Disabled));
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
        let (w, h, p) = native::snapshot(SIZE, runtime(sample(state))).unwrap();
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
