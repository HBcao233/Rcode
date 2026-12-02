//! Module docs 中文 and 🙂.

use std::fmt;

/// A greeting (文档注释).
#[derive(Debug, Clone)]
pub struct Greeter<'a> {
    pub name: &'a str,
    count: usize,
}

impl<'a> Greeter<'a> {
    // line comment with 中文 and 🙂
    pub fn new(name: &'a str) -> Self {
        Self { name, count: 0 }
    }

    /* block comment
       spanning lines */
    fn greet(&mut self, other: Option<&str>) -> String {
        let greeting = format!("Hello, {} \"quoted\" \\ 🙂 中文", self.name);
        let total = self.count + 0x1F + 1_000 + 3.5;
        let c = 'x';
        match other {
            None => greeting,
            Some("x") => format!("{greeting} {total} {c}"),
            Some(name) => name.to_uppercase(),
        }
    }
}

impl<'a> fmt::Display for Greeter<'a> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "Greeter({})", self.name)
    }
}

fn main() {
    let mut greeter = Greeter::new("world");
    println!("{}", greeter.greet(None));
}
