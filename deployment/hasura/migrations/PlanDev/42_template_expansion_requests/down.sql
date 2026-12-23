alter table sequencing.expanded_templates
  drop constraint expanded_template_to_request,
  drop column request_id;

drop table sequencing.template_expansion_request;

call migrations.mark_migration_rolled_back(42);
