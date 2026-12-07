{#
  Fails when the model does not hold exactly `value` rows. Returns one row (the actual count) on failure.
#}
{% test row_count_equals(model, value) %}
select count(*) as actual_rows
from {{ model }}
having count(*) <> {{ value }}
{% endtest %}
