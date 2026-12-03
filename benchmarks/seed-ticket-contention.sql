-- Run in an isolated benchmark database after src/main/resources/db/init.sql.
-- Seeds 3,000 independent orders, 200 warm-up orders, and one shared hot order.
-- Existing orders and tickets are preserved. Take a clean snapshot before repeating a measured run.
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
), fixtures AS (
    SELECT CONCAT('ORD-CONT-', LPAD(order_number, 6, '0')) AS order_no
    FROM benchmark_orders WHERE order_number <= 3000
    UNION ALL
    SELECT CONCAT('ORD-CONT-WARM-', LPAD(order_number, 6, '0'))
    FROM benchmark_orders WHERE order_number <= 200
    UNION ALL
    SELECT 'ORD-CONT-HOT'
)
SELECT fixtures.order_no, 'U1001', '企业级云服务器 4核8G 年付套餐', 1299.00, 'PENDING_SHIP'
FROM fixtures
ORDER BY fixtures.order_no
ON DUPLICATE KEY UPDATE order_no = biz_order.order_no;
