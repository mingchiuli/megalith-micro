//! Shared Redis contract for calendar-period unique visitors (business time: UTC+08:00).
use chrono::{DateTime, FixedOffset, Utc};
use redis::aio::ConnectionManager;

fn keys(now: DateTime<Utc>) -> [String; 4] {
    let local = now.with_timezone(&FixedOffset::east_opt(8 * 3600).unwrap());
    ["day:%F", "week:%G-W%V", "month:%Y-%m", "year:%Y"]
        .map(|period| format!("{{visit_record}}:{}", local.format(period)))
}

pub async fn record(redis: &mut ConnectionManager, ip: &str) -> redis::RedisResult<()> {
    record_in(redis, &keys(Utc::now()), ip).await
}

async fn record_in(
    redis: &mut ConnectionManager,
    keys: &[String; 4],
    ip: &str,
) -> redis::RedisResult<()> {
    redis::cmd("EVAL")
        .arg(include_str!("../script/record-visits.lua"))
        .arg(4)
        .arg(keys)
        .arg(ip)
        .arg(&[2 * 86400, 8 * 86400, 32 * 86400, 367 * 86400])
        .query_async(redis)
        .await
}

pub async fn counts(redis: &mut ConnectionManager) -> redis::RedisResult<[i64; 4]> {
    counts_in(redis, &keys(Utc::now())).await
}

async fn counts_in(
    redis: &mut ConnectionManager,
    keys: &[String; 4],
) -> redis::RedisResult<[i64; 4]> {
    redis::cmd("EVAL")
        .arg(include_str!("../script/count-visits.lua"))
        .arg(4)
        .arg(keys)
        .query_async(redis)
        .await
}

#[cfg(test)]
mod tests {
    use super::*;
    use redis::AsyncCommands;

    #[tokio::test]
    #[ignore = "requires an isolated Redis 8"]
    async fn visits_deduplicate_and_expire_without_a_rollover_job() -> anyhow::Result<()> {
        let mut redis = redis::Client::open(std::env::var("CACHE_TEST_REDIS_URL")?)?
            .get_connection_manager()
            .await?;
        let old = keys("2099-12-30T16:00:00Z".parse()?);
        let new = keys("2099-12-31T16:00:00Z".parse()?);
        assert_eq!(counts_in(&mut redis, &old).await?, [0; 4]);
        record_in(&mut redis, &old, "first").await?;
        record_in(&mut redis, &old, "first").await?;
        record_in(&mut redis, &new, "second").await?;
        assert_eq!(counts_in(&mut redis, &new).await?, [1, 2, 1, 1]);
        for key in &old {
            assert!(redis.ttl::<_, i64>(key).await? > 0);
            redis.expire::<_, ()>(key, 10).await?;
        }
        record_in(&mut redis, &old, "third").await?;
        for key in &old {
            assert!((1..=10).contains(&redis.ttl::<_, i64>(key).await?));
        }
        redis.del::<_, ()>(&old).await?;
        redis.del::<_, ()>(&new).await?;
        Ok(())
    }

    #[test]
    fn year_boundary_uses_business_midnight_and_iso_week_year() {
        let before = keys("2020-12-31T15:59:59Z".parse().unwrap());
        let after = keys("2020-12-31T16:00:00Z".parse().unwrap());
        assert_eq!(before[0], "{visit_record}:day:2020-12-31");
        assert_eq!(
            after,
            [
                "{visit_record}:day:2021-01-01",
                "{visit_record}:week:2020-W53",
                "{visit_record}:month:2021-01",
                "{visit_record}:year:2021",
            ]
        );
        assert_eq!(before[1], after[1]);
        assert_eq!(
            keys("2021-01-03T16:00:00Z".parse().unwrap())[1],
            "{visit_record}:week:2021-W01"
        );
    }
}
