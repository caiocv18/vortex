{#
  Layers land in schemas named after them (bronze, prata, ouro, ref) instead of dbt's default
  <target schema>_<custom schema>, so the Soda contract and analysts query ouro.vendas_semanais.
#}
{% macro generate_schema_name(custom_schema_name, node) -%}
    {%- if custom_schema_name is none -%}
        {{ target.schema }}
    {%- else -%}
        {{ custom_schema_name | trim }}
    {%- endif -%}
{%- endmacro %}
