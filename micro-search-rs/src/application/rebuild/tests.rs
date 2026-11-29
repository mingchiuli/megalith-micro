use super::*;
use std::{collections::BTreeMap, sync::Mutex};

struct Source {
    status: Status,
    public_pages: BTreeMap<i64, Vec<i64>>,
    requests: Mutex<Vec<(i64, usize)>>,
}

impl Source {
    fn new(pages: impl IntoIterator<Item = (i64, Vec<i64>)>, total: u64) -> Self {
        Self {
            status: Status {
                read_only: true,
                ready_events: 0,
                paused_events: 0,
                total,
                published_total: total,
                revision_total: total,
            },
            public_pages: pages.into_iter().collect(),
            requests: Mutex::default(),
        }
    }
}

#[async_trait::async_trait]
impl SnapshotSource for Source {
    async fn status(&self) -> Result<Status> {
        Ok(self.status.clone())
    }
    async fn page(&self, kind: IndexKind, after: i64, limit: usize) -> Result<Vec<Value>> {
        if matches!(kind, IndexKind::Public) {
            self.requests.lock().unwrap().push((after, limit));
        }
        Ok(self
            .public_pages
            .get(&after)
            .into_iter()
            .flatten()
            .map(|id| match kind {
                IndexKind::Public => json!({"id":id, "revision":1}),
                IndexKind::Admin => json!({"blog":{"id":id, "userId":1, "adminRevision":1}}),
                IndexKind::Revision => {
                    json!({"id":id,"blogId":id,"createdBy":1,"historyGeneration":0})
                }
            })
            .collect())
    }
}

#[derive(Default)]
struct Indexes(Mutex<BTreeMap<String, Vec<Value>>>);

#[async_trait::async_trait]
impl IndexWriter for Indexes {
    async fn configure(&self, _: IndexKind, name: &str, _: usize) -> Result<()> {
        self.0.lock().unwrap().insert(name.to_owned(), vec![]);
        Ok(())
    }
    async fn write(&self, index: &str, rows: Vec<Value>) -> Result<()> {
        self.0.lock().unwrap().get_mut(index).unwrap().extend(rows);
        Ok(())
    }
    async fn document_count(&self, index: &str) -> Result<u64> {
        Ok(self.0.lock().unwrap()[index].len() as u64)
    }
}

async fn prepare(source: &Source, indexes: &Indexes, before: &Status) -> Result<Vec<Value>> {
    SnapshotRebuild {
        source,
        writer: indexes,
        batch: 2,
        max_hits: 10,
    }
    .prepare_stages(["public", "admin", "history"], before, &mut Vec::new())
    .await
}

#[tokio::test]
async fn copies_each_page_into_its_own_staging_index() -> Result<()> {
    let source = Source::new([(0, vec![4, 7]), (7, vec![9])], 3);
    let indexes = Indexes::default();
    let report = prepare(&source, &indexes, &source.status).await?;
    assert_eq!(*source.requests.lock().unwrap(), [(0, 2), (7, 2), (9, 2)]);
    assert_eq!(
        report
            .iter()
            .map(|r| r["documents"].as_u64().unwrap())
            .collect::<Vec<_>>(),
        [3, 3, 3]
    );
    let staged = &indexes.0.lock().unwrap()[report[0]["previousIndex"].as_str().unwrap()];
    assert_eq!(
        staged
            .iter()
            .map(|d| d["id"].as_i64().unwrap())
            .collect::<Vec<_>>(),
        [4, 7, 9]
    );
    assert_eq!(staged[0]["deleted"], false);
    Ok(())
}

#[tokio::test]
async fn rejects_bad_pagination_and_inconsistent_snapshots() {
    for (source, expected) in [
        (
            Source::new([(0, vec![1, 2, 3])], 3),
            "oversized snapshot batch",
        ),
        (
            Source::new([(0, vec![1, 2]), (2, vec![2])], 3),
            "invalid snapshot order",
        ),
        (
            Source::new([(0, vec![1])], 2),
            "source and rebuilt index counts do not agree",
        ),
    ] {
        let err = prepare(&source, &Indexes::default(), &source.status)
            .await
            .unwrap_err();
        assert_eq!(err.downcast_ref::<Conflict>().unwrap().0, expected);
    }
    let mut source = Source::new([], 0);
    let before = source.status.clone();
    source.status.revision_total = 1;
    let err = prepare(&source, &Indexes::default(), &before)
        .await
        .unwrap_err();
    assert_eq!(
        err.downcast_ref::<Conflict>().unwrap().0,
        "blog source changed during rebuild"
    );
}
