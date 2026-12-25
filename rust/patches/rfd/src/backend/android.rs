//! Android: the app shows its own pickers. It installs one [`Picker`]; every file request goes to it with a [`Reply`]
//! that may be answered from any thread. Without a picker, and for message boxes, the answer is a cancel.

use super::{AsyncFilePickerDialogImpl, AsyncFileSaveDialogImpl, AsyncFolderPickerDialogImpl, AsyncMessageDialogImpl, DialogFutureType};
use super::{FilePickerDialogImpl, FileSaveDialogImpl, FolderPickerDialogImpl, MessageDialogImpl};
use crate::file_dialog::FileDialog;
use crate::message_dialog::{MessageDialog, MessageDialogResult};
use crate::FileHandle;
use std::future::Future;
use std::path::PathBuf;
use std::pin::Pin;
use std::sync::{Arc, Mutex, OnceLock, PoisonError};
use std::task::{Context, Poll, Waker};

/// What a picker is asked for.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PickKind {
    Open,
    OpenMany,
    Folder,
    Save,
}

/// One request: the file types are (name, extensions without the dot).
#[derive(Clone, Debug)]
pub struct Pick {
    pub kind: PickKind,
    pub title: Option<String>,
    pub filters: Vec<(String, Vec<String>)>,
    pub directory: Option<PathBuf>,
    pub file_name: Option<String>,
}

#[derive(Default)]
struct Slot {
    answer: Option<Vec<PathBuf>>,
    waker: Option<Waker>,
}

/// Takes the chosen paths; empty is a cancel. Dropping it unanswered cancels too.
pub struct Reply(Arc<Mutex<Slot>>);

impl Reply {
    pub fn send(self, paths: Vec<PathBuf>) {
        self.answer(paths);
    }

    fn answer(&self, paths: Vec<PathBuf>) {
        let mut slot = self.0.lock().unwrap_or_else(PoisonError::into_inner);
        if slot.answer.is_none() {
            slot.answer = Some(paths);
        }
        if let Some(waker) = slot.waker.take() {
            waker.wake();
        }
    }
}

impl Drop for Reply {
    fn drop(&mut self) {
        self.answer(Vec::new());
    }
}

type Picker = Box<dyn Fn(Pick, Reply) + Send + Sync>;
static PICKER: OnceLock<Picker> = OnceLock::new();

/// Installs the app's picker; the first one stays.
pub fn set_picker(picker: impl Fn(Pick, Reply) + Send + Sync + 'static) {
    let _ = PICKER.set(Box::new(picker));
}

struct Answered(Arc<Mutex<Slot>>);

impl Future for Answered {
    type Output = Vec<PathBuf>;
    fn poll(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Self::Output> {
        let mut slot = self.0.lock().unwrap_or_else(PoisonError::into_inner);
        match slot.answer.take() {
            Some(paths) => Poll::Ready(paths),
            None => {
                slot.waker = Some(cx.waker().clone());
                Poll::Pending
            }
        }
    }
}

fn ask(dialog: FileDialog, kind: PickKind) -> Answered {
    let slot = Arc::new(Mutex::new(Slot::default()));
    let reply = Reply(slot.clone());
    let pick = Pick {
        kind,
        title: dialog.title,
        filters: dialog.filters.into_iter().map(|f| (f.name, f.extensions)).collect(),
        directory: dialog.starting_directory,
        file_name: dialog.file_name,
    };
    if let Some(picker) = PICKER.get() {
        picker(pick, reply);
    }
    Answered(slot)
}

fn one(answer: Answered) -> DialogFutureType<Option<FileHandle>> {
    Box::pin(async move { answer.await.into_iter().next().map(FileHandle::from) })
}

fn many(answer: Answered) -> DialogFutureType<Option<Vec<FileHandle>>> {
    Box::pin(async move {
        let paths = answer.await;
        (!paths.is_empty()).then(|| paths.into_iter().map(FileHandle::from).collect())
    })
}

impl AsyncFilePickerDialogImpl for FileDialog {
    fn pick_file_async(self) -> DialogFutureType<Option<FileHandle>> {
        one(ask(self, PickKind::Open))
    }
    fn pick_files_async(self) -> DialogFutureType<Option<Vec<FileHandle>>> {
        many(ask(self, PickKind::OpenMany))
    }
}

impl AsyncFolderPickerDialogImpl for FileDialog {
    fn pick_folder_async(self) -> DialogFutureType<Option<FileHandle>> {
        one(ask(self, PickKind::Folder))
    }
    fn pick_folders_async(self) -> DialogFutureType<Option<Vec<FileHandle>>> {
        many(ask(self, PickKind::Folder))
    }
}

impl AsyncFileSaveDialogImpl for FileDialog {
    fn save_file_async(self) -> DialogFutureType<Option<FileHandle>> {
        one(ask(self, PickKind::Save))
    }
}

// A blocking picker would stop the event loop that has to show it, so the synchronous dialogs always cancel.
impl FilePickerDialogImpl for FileDialog {
    fn pick_file(self) -> Option<PathBuf> {
        None
    }
    fn pick_files(self) -> Option<Vec<PathBuf>> {
        None
    }
}

impl FolderPickerDialogImpl for FileDialog {
    fn pick_folder(self) -> Option<PathBuf> {
        None
    }
    fn pick_folders(self) -> Option<Vec<PathBuf>> {
        None
    }
}

impl FileSaveDialogImpl for FileDialog {
    fn save_file(self) -> Option<PathBuf> {
        None
    }
}

impl MessageDialogImpl for MessageDialog {
    fn show(self) -> MessageDialogResult {
        MessageDialogResult::Cancel
    }
}

impl AsyncMessageDialogImpl for MessageDialog {
    fn show_async(self) -> DialogFutureType<MessageDialogResult> {
        Box::pin(async { MessageDialogResult::Cancel })
    }
}
