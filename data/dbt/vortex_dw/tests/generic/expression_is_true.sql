{#
  Fails on every row where `expression` is not true (false or null), so a null never passes silently.
#}
{% test expression_is_true(model, expression, column_name=none) %}
select *
from {{ model }}
where not coalesce(({{ expression }}), false)
{% endtest %}
