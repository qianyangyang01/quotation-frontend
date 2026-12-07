-- Previous models retain their existing eligibility and stored price projections.
ALTER FUNCTION logistics_price_row_quote_supported(jsonb) RENAME TO logistics_price_row_quote_supported_v67;
CREATE FUNCTION logistics_price_row_quote_supported(price jsonb) RETURNS boolean LANGUAGE sql IMMUTABLE AS $$
SELECT CASE WHEN price->>'pricingModel'='sf-ph-first-next-100g' THEN coalesce(
    price @> '{"countryCode":"PH","sourceSheet":"国际电商专递-CD","currency":"CNY","firstWeightKg":0.1,"nextWeightKg":0.1,"billingStepKg":0.1,"minChargeWeightKg":0.1,"weightFromKg":0,"weightToKg":30,"weightFromInclusive":false,"weightToInclusive":true,"pricePerKg":0,"registrationFee":0,"surcharge":0,"intervalPrice":0}'::jsonb
    AND price->>'zoneName' IN ('PH-1','PH-2','PH-3','PH-4')
    AND price @? '$.firstWeightPrice ? (@.type() == "number" && @ > 0)'
    AND price @? '$.nextWeightPrice ? (@.type() == "number" && @ > 0)'
    AND price->>'zonePostalCode' ~ '^[0-9]{4}(,[0-9]{4})*$'
    AND coalesce(price->>'pendingReason','')='' AND coalesce(price->>'blockingReason','')=''
    AND (NOT price ? 'billingStepBands' OR price->'billingStepBands'='null'::jsonb),false)
    ELSE logistics_price_row_quote_supported_v67(price) END;
$$;

CREATE OR REPLACE FUNCTION public.logistics_quote_read_rows(source jsonb)
 RETURNS jsonb
 LANGUAGE sql
 IMMUTABLE
AS $function$
SELECT coalesce(jsonb_agg(
  (SELECT coalesce(jsonb_object_agg(field.key,field.value),'{}'::jsonb)
   FROM jsonb_each(item) field WHERE (item->>'pricingModel'='sf-ph-first-next-100g' AND field.key='zonePostalCode') OR field.key = ANY(ARRAY['areaName','countryCode','etaMinDays','etaMaxDays','etaStatus','prohibitedMarks','allowedMarks','maxPerimeterCm','maxSideCm','volumeDivisor','weightFromKg','weightToKg','startWeightKg','pricePerKg','minChargeWeightKg','firstWeightKg','firstWeightPrice','nextWeightKg','nextWeightPrice','intervalPrice','registrationFee','pricingModel','surcharge','fuelSurchargeRate','prohibitGeneralCargo','volumetric','phoneRequired','zoneName','zoneExclude','weightFromInclusive','weightToInclusive','pendingReason','currency','billingStepKg','sourceSheet','billingStepBands']))
  ORDER BY ordinal),'[]'::jsonb)
FROM jsonb_array_elements(CASE WHEN jsonb_typeof(source->'rows')='array' THEN source->'rows' ELSE '[]'::jsonb END)
  WITH ORDINALITY AS prices(original,ordinal)
CROSS JOIN LATERAL (SELECT logistics_rounding_notes(original) AS item) rounded
WHERE logistics_price_row_quote_supported(item);
$function$;

CREATE OR REPLACE FUNCTION public.logistics_version_quote_ready(selected_version uuid)
 RETURNS boolean
 LANGUAGE sql
 STABLE
AS $function$
SELECT EXISTS (
  SELECT 1 FROM logistics_version v JOIN logistics_channel c ON c.id=v.channel_id
  JOIN logistics_billing_acceptance a ON a.version_id=v.id
  WHERE v.id=selected_version AND v.status='published' AND a.rows_fingerprint=v.rows_fingerprint
    AND ((a.kind IN ('verified','validated-import') AND a.engine_version IN ('logistics-billing-v3','logistics-billing-v4','logistics-billing-v5','logistics-billing-v6','logistics-billing-v7','logistics-billing-v8','logistics-billing-v9','logistics-billing-v10','logistics-billing-v11'))
      OR (a.kind='legacy' AND c.dataset_id='00000000-0000-0000-0000-000000000001'))
    AND (NOT (v.quote_rows @> '[{"pricingModel":"sf-ph-first-next-100g"}]'::jsonb) OR (
        a.engine_version='logistics-billing-v11'
        AND (SELECT count(DISTINCT row->>'zoneName')=4 AND count(*)=4 FROM jsonb_array_elements(v.quote_rows) row WHERE row->>'pricingModel'='sf-ph-first-next-100g')))
    AND EXISTS (SELECT 1 FROM jsonb_array_elements(v.quote_rows) item WHERE logistics_price_row_quote_supported(item))
    AND (NOT EXISTS (SELECT 1 FROM jsonb_array_elements(v.quote_rows) item WHERE item->>'pricingModel'='per-piece-500g')
         OR a.engine_version IN ('logistics-billing-v6','logistics-billing-v7','logistics-billing-v8','logistics-billing-v9','logistics-billing-v10','logistics-billing-v11'))
    AND (NOT EXISTS (SELECT 1 FROM jsonb_array_elements(v.quote_rows) item WHERE item->>'pricingModel'='per-kg-1g')
         OR a.engine_version IN ('logistics-billing-v7','logistics-billing-v8','logistics-billing-v9','logistics-billing-v10','logistics-billing-v11'))
    AND (NOT EXISTS (SELECT 1 FROM jsonb_array_elements(v.quote_rows) item WHERE item->>'pricingModel'='per-kg-1g-ceil-cny')
         OR a.engine_version IN ('logistics-billing-v10','logistics-billing-v11'))
);
$function$;
