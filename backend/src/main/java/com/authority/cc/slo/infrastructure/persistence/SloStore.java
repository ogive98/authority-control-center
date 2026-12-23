package com.authority.cc.slo.infrastructure.persistence;

import com.authority.cc.slo.domain.SloAggregate;
import com.authority.cc.slo.domain.SloEndpoint;
import com.authority.cc.slo.domain.SloMinuteSample;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SloStore {

    public record AggregatedPoint(Instant bucketStart, SloEndpoint endpoint, SloAggregate aggregate) {}

    private final JdbcClient jdbc;

    public SloStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void upsert(List<SloMinuteSample> samples) {
        String sql = """
                insert into cc_slo_minute
                  (bucket_start, endpoint, requests, errors, le_50, le_100, le_200, le_300, le_500,
                   le_1000, le_2000, le_5000, le_10000, le_inf, max_ms, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now())
                on conflict (bucket_start, endpoint) do update set
                  requests = cc_slo_minute.requests + excluded.requests,
                  errors = cc_slo_minute.errors + excluded.errors,
                  le_50 = cc_slo_minute.le_50 + excluded.le_50,
                  le_100 = cc_slo_minute.le_100 + excluded.le_100,
                  le_200 = cc_slo_minute.le_200 + excluded.le_200,
                  le_300 = cc_slo_minute.le_300 + excluded.le_300,
                  le_500 = cc_slo_minute.le_500 + excluded.le_500,
                  le_1000 = cc_slo_minute.le_1000 + excluded.le_1000,
                  le_2000 = cc_slo_minute.le_2000 + excluded.le_2000,
                  le_5000 = cc_slo_minute.le_5000 + excluded.le_5000,
                  le_10000 = cc_slo_minute.le_10000 + excluded.le_10000,
                  le_inf = cc_slo_minute.le_inf + excluded.le_inf,
                  max_ms = greatest(cc_slo_minute.max_ms, excluded.max_ms),
                  updated_at = now()
                """;
        for (SloMinuteSample sample : samples) {
            SloAggregate agg = sample.aggregate();
            long[] buckets = agg.buckets();
            jdbc.sql(sql)
                    .params(
                            Timestamp.from(sample.bucketStart()),
                            sample.endpoint().key(),
                            agg.requests(),
                            agg.errors(),
                            buckets[0], buckets[1], buckets[2], buckets[3], buckets[4],
                            buckets[5], buckets[6], buckets[7], buckets[8], buckets[9],
                            agg.maxMs())
                    .update();
        }
    }

    public List<AggregatedPoint> aggregate(Instant from, Instant to, long stepSeconds) {
        String sql = """
                select to_timestamp((floor(extract(epoch from bucket_start) / ?::numeric) * ?::numeric)::double precision)
                         as bucket_start,
                       endpoint,
                       sum(requests) as requests,
                       sum(errors) as errors,
                       sum(le_50) as le_50,
                       sum(le_100) as le_100,
                       sum(le_200) as le_200,
                       sum(le_300) as le_300,
                       sum(le_500) as le_500,
                       sum(le_1000) as le_1000,
                       sum(le_2000) as le_2000,
                       sum(le_5000) as le_5000,
                       sum(le_10000) as le_10000,
                       sum(le_inf) as le_inf,
                       max(max_ms) as max_ms
                from cc_slo_minute
                where bucket_start >= ? and bucket_start <= ?
                group by 1, endpoint
                order by 1, endpoint
                """;
        return jdbc.sql(sql)
                .params(stepSeconds, stepSeconds, Timestamp.from(from), Timestamp.from(to))
                .query((rs, rowNum) -> {
                    long[] buckets = {
                        rs.getLong("le_50"), rs.getLong("le_100"), rs.getLong("le_200"), rs.getLong("le_300"),
                        rs.getLong("le_500"), rs.getLong("le_1000"), rs.getLong("le_2000"), rs.getLong("le_5000"),
                        rs.getLong("le_10000"), rs.getLong("le_inf")
                    };
                    SloAggregate aggregate = new SloAggregate(
                            rs.getLong("requests"),
                            rs.getLong("errors"),
                            buckets,
                            rs.getInt("max_ms"));
                    return new AggregatedPoint(
                            rs.getTimestamp("bucket_start").toInstant(),
                            SloEndpoint.fromKey(rs.getString("endpoint")),
                            aggregate);
                })
                .list();
    }

    public Instant latestBucket(SloEndpoint endpoint) {
        return jdbc.sql("select max(bucket_start) as latest from cc_slo_minute where endpoint = ?")
                .param(endpoint.key())
                .query((rs, rowNum) -> {
                    Timestamp latest = rs.getTimestamp("latest");
                    return latest == null ? null : latest.toInstant();
                })
                .optional()
                .orElse(null);
    }

    public int deleteBefore(Instant cutoff) {
        return jdbc.sql("delete from cc_slo_minute where bucket_start < ?")
                .param(Timestamp.from(cutoff))
                .update();
    }
}
