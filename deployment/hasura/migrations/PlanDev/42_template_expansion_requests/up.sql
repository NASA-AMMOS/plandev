/**
  Create new Request Table
 */
create table sequencing.template_expansion_request(
  id integer generated always as identity,

  -- Request Parameters
  seq_ids text[] not null,
  simulation_dataset_id integer not null,
  request_reason text null,
  force boolean not null,

  -- Additional Metadata
  requested_by text null,
  requested_at timestamptz not null default now(),
  constraint_request_id integer null,

  -- Request results
  success boolean not null,
  reason jsonb null,
  suppressed_warnings jsonb[] null,

  -- Table Keys
  primary key (id),

  foreign key (simulation_dataset_id)
    references merlin.simulation_dataset
    on delete cascade,
  foreign key (requested_by)
    references permissions.users
    on update cascade
    on delete set null,
  foreign key (constraint_request_id)
    references merlin.constraint_request
    on delete set null
);

comment on table sequencing.template_expansion_request is e''
  'A record of the inputs for template expansion.';

comment on column sequencing.template_expansion_request.id is e''
  'The generated unique identifier for a request.';

comment on column sequencing.template_expansion_request.seq_ids is e''
  'The set of sequence identifiers that were requested to be expanded.';
comment on column sequencing.template_expansion_request.simulation_dataset_id is e''
  'The simulation dataset that the sequences were requested to be expanded against.';
comment on column sequencing.template_expansion_request.request_reason is e''
  'The reason, if any, that the requester gave for running template expansion.';
comment on column sequencing.template_expansion_request.force is e''
  'Whether issues with constraints should block expansion.'
  'If true, expansion will run run regardless of the status of constraints.';
comment on column sequencing.template_expansion_request.requested_by is e''
  'The user who requested this expansion.';
comment on column sequencing.template_expansion_request.requested_at is e''
  'When this request ran.';
comment on column sequencing.template_expansion_request.constraint_request_id is e''
  'If present, the constraint run that template expansion referenced during its prechecks.';
comment on column sequencing.template_expansion_request.success is e''
  'Whether this expansion run was successful.';
comment on column sequencing.template_expansion_request.reason is e''
  'If present, the reason why expansion failed.';
comment on column sequencing.template_expansion_request.suppressed_warnings is e''
  'If present, any warnings generated during constraints precheck that were ignored.';

/**
  Create foreign key to new table on the results table
 */
alter table sequencing.expanded_templates
  add column request_id integer,
  add constraint expanded_template_to_request;

comment on column sequencing.expanded_templates.request_id is e''
  'The request that spawned this template expansion.';

/**
  Data migration: generate a requests for each result we have
 */
-- Add a temporary column to the requests table to store which results generated them
alter table sequencing.template_expansion_request
  add column result_id integer;

with req_to_results(req_id, result_id) as (
  insert into sequencing.template_expansion_request (seq_ids, simulation_dataset_id, force, requested_at, success, result_id)
    select array[et.seq_id], et.simulation_dataset_id, false, et.created_at, true, et.id
    from sequencing.expanded_templates et
    returning id, result_id)
update sequencing.expanded_templates templates
  set request_id = r2r.req_id
  from req_to_results r2r
  where r2r.result_id = templates.id;

-- Remove the extra column
alter table sequencing.template_expansion_request
  drop column result_id;

/**
  Make request_id column not null on expanded templates
 */
alter table sequencing.expanded_templates
  alter column request_id set not null;

call migrations.mark_migration_applied(42);
