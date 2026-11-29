use std::{
    any::Any,
    collections::BTreeSet,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

use moka::{Expiry, sync::Cache};

#[derive(Clone)]
struct Entry {
    value: Arc<dyn Any + Send + Sync>,
    deadline: Instant,
}

struct EntryExpiry;

impl Expiry<String, Entry> for EntryExpiry {
    fn expire_after_create(
        &self,
        _: &String,
        entry: &Entry,
        created_at: Instant,
    ) -> Option<Duration> {
        Some(entry.deadline.saturating_duration_since(created_at))
    }

    fn expire_after_update(
        &self,
        _: &String,
        entry: &Entry,
        updated_at: Instant,
        _: Option<Duration>,
    ) -> Option<Duration> {
        Some(entry.deadline.saturating_duration_since(updated_at))
    }
}

#[derive(Clone)]
pub(crate) struct LocalCache {
    entries: Cache<String, Entry>,
    jitter: f64,
    generation: Arc<Mutex<u64>>,
}

impl LocalCache {
    pub fn new(capacity: usize, maximum: u64, jitter: f64) -> Self {
        Self {
            entries: Cache::builder()
                .initial_capacity(capacity)
                .max_capacity(maximum)
                .expire_after(EntryExpiry)
                .build(),
            jitter,
            generation: Arc::default(),
        }
    }

    pub fn get<T: Clone + Send + Sync + 'static>(&self, key: &str) -> Option<T> {
        let entry = self.entries.get(key)?;
        entry.value.downcast_ref().cloned()
    }

    pub fn generation(&self) -> u64 {
        *self.generation.lock().unwrap()
    }

    pub fn put<T: Clone + Send + Sync + 'static>(
        &self,
        generation: u64,
        key: &str,
        value: &T,
        ttl: Duration,
    ) {
        if ttl.is_zero() {
            return;
        }
        let factor = 1.0 - self.jitter * rand::random::<f64>();
        let deadline = Instant::now() + ttl.mul_f64(factor);
        let entry = Entry {
            value: Arc::new(value.clone()),
            deadline,
        };
        let current = self.generation.lock().unwrap();
        if *current != generation {
            return;
        }
        self.entries.insert(key.to_owned(), entry);
    }

    pub fn invalidate(&self, keys: &BTreeSet<String>) {
        let mut generation = self.generation.lock().unwrap();
        *generation = generation.wrapping_add(1);
        for key in keys {
            self.entries.invalidate(key);
        }
    }
    pub fn clear(&self) {
        let mut generation = self.generation.lock().unwrap();
        *generation = generation.wrapping_add(1);
        self.entries.invalidate_all();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn invalidation_between_read_and_promotion_discards_the_old_value() {
        for full in [false, true] {
            let cache = LocalCache::new(4, 4, 0.0);
            let observed = cache.generation();
            let ttl = Duration::from_secs(60);
            cache.put(observed, "other", &1, ttl);
            let (resume, paused) = std::sync::mpsc::channel();
            std::thread::scope(|scope| {
                let cache = &cache;
                scope.spawn(move || {
                    paused.recv().unwrap();
                    cache.put(observed, "key", &2, ttl);
                });
                if full {
                    cache.clear();
                } else {
                    cache.invalidate(&BTreeSet::from(["key".to_owned()]));
                }
                resume.send(()).unwrap();
            });
            assert_eq!(cache.get::<i32>("key"), None);
            assert_eq!(cache.get::<i32>("other"), (!full).then_some(1));
        }
    }
}
