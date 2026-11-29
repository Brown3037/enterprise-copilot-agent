-- Run in an isolated benchmark database after src/main/resources/db/init.sql.
-- Warm-up consumes the first 50 orders, and the measured run consumes the next 1,000.
INSERT INTO biz_order (order_no, user_id, product_name, amount, status)
WITH RECURSIVE digits(n) AS (
    SELECT 0
    UNION ALL
    SELECT n + 1 FROM digits WHERE n < 9
), benchmark_orders AS (
    SELECT 1 + ones.n + 10 * tens.n + 100 * hundreds.n + 1000 * thousands.n AS order_number
    FROM digits AS ones
    CROSS JOIN digits AS tens
    CROSS JOIN digits AS hundreds
    CROSS JOIN digits AS thousands
)
SELECT CONCAT('ORD-BENCH-', LPAD(order_number, 6, '0')),
       'U1001', '企业级云服务器 4核8G 年付套餐', 1299.00, 'PENDING_SHIP'
FROM benchmark_orders
WHERE order_number <= 1050
ORDER BY order_number;
