create table cc_slo_minute (
  bucket_start timestamptz not null,
  endpoint text not null,
  requests bigint not null default 0,
  errors bigint not null default 0,
  le_50 bigint not null default 0,
  le_100 bigint not null default 0,
  le_200 bigint not null default 0,
  le_300 bigint not null default 0,
  le_500 bigint not null default 0,
  le_1000 bigint not null default 0,
  le_2000 bigint not null default 0,
  le_5000 bigint not null default 0,
  le_10000 bigint not null default 0,
  le_inf bigint not null default 0,
  max_ms integer not null default 0,
  updated_at timestamptz not null default now(),
  constraint cc_slo_minute_pkey primary key (bucket_start, endpoint),
  constraint cc_slo_minute_endpoint_check check (endpoint in ('health', 'login', 'heartbeat', 'license')),
  constraint cc_slo_minute_nonnegative_check check (
    requests >= 0 and errors >= 0 and max_ms >= 0 and le_50 >= 0 and le_100 >= 0 and le_200 >= 0
    and le_300 >= 0 and le_500 >= 0 and le_1000 >= 0 and le_2000 >= 0 and le_5000 >= 0
    and le_10000 >= 0 and le_inf >= 0
  )
);

create index cc_slo_minute_bucket_idx on cc_slo_minute (bucket_start);
