-- "Below zero up to" (leave_plan_type_rules.negative_balance_limit_days) only borrows credits still to come this year
-- (V365), so the most it can be is what is still to come after the first credit: days - days x months per period / 12
-- (2 decimals, half up, as the credit schedule), or all of the days when credited at the end of each period. Saving a
-- plan now refuses more (LeavePlanService#advanceCeiling). Values saved earlier above it are lowered to it, so those
-- plans can be saved again. Nothing changes for employees: the balance check already caps advance leave at the
-- credits still to come. Rows within their ceiling (and 0 = not allowed) are left alone.

UPDATE leave_plan_type_rules r
SET negative_balance_limit_days = c.ceiling
FROM (
    SELECT id,
           GREATEST(0, CASE
               WHEN credit_timing = 'END' THEN days
               ELSE days - ROUND(days * (CASE credit_frequency
                                             WHEN 'MONTHLY' THEN 1
                                             WHEN 'QUARTERLY' THEN 3
                                             WHEN 'HALF_YEARLY' THEN 6
                                             ELSE 12 END) / 12.0, 2)
           END) AS ceiling
    FROM leave_plan_type_rules
    WHERE days IS NOT NULL
) c
WHERE r.id = c.id
  AND r.negative_balance_limit_days > 0
  AND r.negative_balance_limit_days > c.ceiling;
