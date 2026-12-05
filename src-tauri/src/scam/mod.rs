pub mod auth;
pub mod brands;
pub mod domain;
pub mod rules;
pub mod store;

pub use crate::categorize::Reason;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Level {
    None,
    Caution,
    Warning,
}

impl Level {
    pub fn as_str(self) -> &'static str {
        match self {
            Level::None => "none",
            Level::Caution => "caution",
            Level::Warning => "warning",
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct Assessment {
    pub level: Level,
    pub reasons: Vec<Reason>,
}
