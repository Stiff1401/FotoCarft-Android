//! Android has no trash that apps can move files to, so nothing is ever removed here.

use crate::{Error, TrashContext};
use std::path::PathBuf;

#[derive(Clone, Default, Debug)]
pub struct PlatformTrashContext;

impl PlatformTrashContext {
    pub const fn new() -> Self {
        Self
    }
}

impl TrashContext {
    pub(crate) fn delete_all_canonicalized(&self, _full_paths: Vec<PathBuf>) -> Result<(), Error> {
        Err(Error::Unknown { description: "Android has no trash".into() })
    }
}
