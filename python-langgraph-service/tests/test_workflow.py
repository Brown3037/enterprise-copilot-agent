import json
from unittest.mock import ANY, Mock, patch
from uuid import UUID

import httpx
import pytest
from fastapi.testclient import TestClient

from app.main import Settings, create_app
from app.state import Order, PolicyDecision, TicketReceipt

ORDER = {
    "orderNo": "ORD-2026001", "productName": "云服务器", "amount": "1299.00", "status": "PENDING_SHIP",
    "eligibleTicketTypes": ["REFUND"],
}
POLICY = "CLOUD-PENDING-REFUND：云服务器待发货时可登记退款申请。"
AUTH = {"Authorization": "Bearer test-workflow-token"}
SUBMIT = "请为订单 ORD-2026001 申请退款，原因是项目取消。"


@pytest.fixture
def callbacks():
    fetch = Mock()
    fetch.invoke.return_value = [Order.model_validate(ORDER)]
    create = Mock()
    create.invoke.return_value = TicketReceipt(
        status="CREATED", ticketNo="TKT-20261124-1000", message="已登记待审核工单 TKT-20261124-1000"
    )
    return fetch, create


def payload(message=SUBMIT, policy=POLICY):
    return {"session_id": "phase8-test", "user_id": "U1001", "message": message, "rag_policy": policy}


def execute(callbacks, body=None, mode="mock", model=None, headers=AUTH):
    settings = Settings(token="test-workflow-token", mode=mode, api_key="fake-test-key" if model else "")
    with patch("app.main.build_java_tools", return_value=callbacks), patch("app.main.get_llm", return_value=model):
        with TestClient(create_app(settings)) as client:
            return client.post("/workflow/execute", headers=headers, json=body or payload())


def test_auto_ticket_uses_java_receipt_in_mock_mode(callbacks):
    response = execute(callbacks)
    assert response.status_code == 200
    result = response.json()
    assert result["route_taken"] == "AUTO_TICKET"
    assert result["node_trace"] == ["fetch_orders", "analyze_policy", "auto_ticket_via_java", "compose_reply"]
    assert "TKT-20261124-1000" in result["final_reply"]
    callbacks[0].invoke.assert_called_once_with({"user_id": "U1001"})
    callbacks[1].invoke.assert_called_once_with({
        "user_id": "U1001", "order_no": "ORD-2026001", "ticket_type": "REFUND", "reason": "项目取消",
        "idempotency_key": ANY,
    })


@pytest.mark.parametrize("supplied_key", [None, "Refund:Workflow_01.A"])
def test_workflow_forwards_one_idempotency_key_per_http_call(supplied_key):
    ticket_keys = []

    def java(request):
        assert request.headers["Authorization"] == AUTH["Authorization"]
        if request.url.path == "/api/internal/orders":
            assert "Idempotency-Key" not in request.headers
            return httpx.Response(200, json={"code": 200, "data": [ORDER]})
        assert request.method == "POST" and request.url.path == "/api/internal/tickets"
        ticket_keys.append(request.headers["Idempotency-Key"])
        assert json.loads(request.content) == {
            "userId": "U1001", "orderNo": "ORD-2026001", "ticketType": "REFUND", "reason": "项目取消",
        }
        return httpx.Response(200, json={"code": 200, "data": {
            "status": "CREATED", "ticketNo": "TKT-20261124-1000", "message": "已登记待审核工单",
        }})

    transport = httpx.MockTransport(java)
    settings = Settings(token="test-workflow-token")
    headers = AUTH if supplied_key is None else {**AUTH, "Idempotency-Key": supplied_key}
    with patch("app.tools.Client", side_effect=lambda **kwargs: httpx.Client(transport=transport, **kwargs)):
        with TestClient(create_app(settings)) as client:
            for _ in range(2):
                response = client.post("/workflow/execute", headers=headers, json=payload())
                assert response.status_code == 200
                assert response.json()["route_taken"] == "AUTO_TICKET"

    assert len(ticket_keys) == 2
    if supplied_key is None:
        assert ticket_keys[0] != ticket_keys[1]
        assert all(UUID(key).version == 4 for key in ticket_keys)
    else:
        assert ticket_keys == [supplied_key, supplied_key]


@pytest.mark.parametrize("invalid_key", ["", "two words", "not/allowed", "a" * 129])
def test_invalid_idempotency_key_is_rejected_before_callbacks(callbacks, invalid_key):
    response = execute(callbacks, headers={**AUTH, "Idempotency-Key": invalid_key})
    assert response.status_code == 400
    assert response.json()["detail"] == "Invalid Idempotency-Key"
    callbacks[0].invoke.assert_not_called()
    callbacks[1].invoke.assert_not_called()


@pytest.mark.parametrize(("java_status", "workflow_status", "detail"), [
    (409, 409, "Idempotency-Key is already bound to a different ticket request"),
    (503, 502, "Java callback failed or timed out"),
])
def test_ticket_callback_preserves_only_idempotency_conflicts(java_status, workflow_status, detail):
    def java(request):
        if request.url.path == "/api/internal/orders":
            return httpx.Response(200, json={"code": 200, "data": [ORDER]})
        assert request.method == "POST" and request.url.path == "/api/internal/tickets"
        assert request.headers["Idempotency-Key"] == "conflicting-key"
        return httpx.Response(java_status, json={"detail": "Java's internal error detail"})

    transport = httpx.MockTransport(java)
    with patch("app.tools.Client", side_effect=lambda **kwargs: httpx.Client(transport=transport, **kwargs)):
        with TestClient(create_app(Settings(token="test-workflow-token"))) as client:
            response = client.post("/workflow/execute", headers={**AUTH, "Idempotency-Key": "conflicting-key"},
                                   json=payload())

    assert response.status_code == workflow_status
    assert response.json() == {"detail": detail}


def test_dedicated_service_escalates_without_writing(callbacks):
    callbacks[0].invoke.return_value = [Order.model_validate({
        **ORDER, "productName": "企业专线宽带", "status": "COMPLETED", "eligibleTicketTypes": [],
        "manualReviewReason": "企业专线订单需转人工核对。",
    })]

    response = execute(callbacks)
    assert response.status_code == 200
    result = response.json()
    assert result["route_taken"] == "HUMAN_ESCALATION"
    assert result["node_trace"] == ["fetch_orders", "analyze_policy", "human_escalation", "compose_reply"]
    assert result["human_review"] == {
        "user_id": "U1001", "order_no": "ORD-2026001", "reason": "企业专线订单需转人工核对。", "status": "DRAFT",
    }
    callbacks[1].invoke.assert_not_called()


@pytest.mark.parametrize("message", [
    "订单 ORD-2026001 可以申请退款吗？",
    "请为订单 ORD-2026001 申请退款，原因是项目取消；不要提交。",
    "请为订单 ORD-2026001 申请退款，原因是我不要提交工单。",
    "请为订单 ORD-2026001 申请退款，原因是 ORD-2026002 关联订单取消。",
    "请为订单 ORD-2026001 申请退款，原因是。",
])
def test_model_cannot_authorize_writes_for_consultations(callbacks, message):
    model = Mock()
    model.invoke.return_value = PolicyDecision(decision="AUTO_TICKET", explanation="建议自动建单。")
    response = execute(callbacks, payload(message), mode="live", model=model)
    assert response.status_code == 200
    assert response.json()["route_taken"] == "INFO_ONLY"
    callbacks[1].invoke.assert_not_called()


def test_java_rejection_after_read_is_escalated(callbacks):
    callbacks[1].invoke.return_value = TicketReceipt(status="REJECTED", message="订单状态已变更")
    response = execute(callbacks)
    assert response.status_code == 200
    result = response.json()
    assert result["route_taken"] == "HUMAN_ESCALATION"
    assert result["node_trace"] == [
        "fetch_orders", "analyze_policy", "auto_ticket_via_java", "human_escalation", "compose_reply",
    ]
    assert result["human_review"]["reason"] == "订单状态已变更"
    callbacks[1].invoke.assert_called_once()


@pytest.mark.parametrize("consultation_policy", ["", POLICY])
def test_missing_policy_escalates_without_writing(callbacks, consultation_policy):
    response = execute(callbacks, {**payload(policy=""), "consultation_policy": consultation_policy})
    assert response.status_code == 200
    assert response.json()["route_taken"] == "HUMAN_ESCALATION"
    callbacks[1].invoke.assert_not_called()


def test_live_model_can_use_consultation_evidence_without_order_policy(callbacks):
    guidance = "申请软件订阅电子发票需提供订单号、发票抬头和电子邮箱。"
    question = "开软件订阅电子发票要准备什么？"
    model = Mock()
    model.invoke.return_value = PolicyDecision(decision="INFO_ONLY", explanation=guidance)

    response = execute(callbacks, {**payload(question, policy=""), "consultation_policy": guidance},
                       mode="live", model=model, headers={**AUTH, "Idempotency-Key": "consultation-key"})

    assert response.status_code == 200
    assert response.json()["route_taken"] == "INFO_ONLY"
    assert response.json()["final_reply"] == guidance
    model_input = json.loads(model.invoke.call_args.args[0][-1].content)
    assert model_input["server_route"] == "INFO_ONLY"
    assert model_input["rag_policy"] == ""
    assert model_input["consultation_policy"] == guidance
    assert "idempotency_key" not in model_input
    callbacks[1].invoke.assert_not_called()


def test_service_credentials_are_required_before_callbacks(callbacks):
    response = execute(callbacks, headers={})
    assert response.status_code == 401
    callbacks[0].invoke.assert_not_called()


def test_callback_preserves_java_user_identity_without_trimming(callbacks):
    callbacks[0].invoke.return_value = []
    response = execute(callbacks, {**payload(), "user_id": " U1001 "})
    assert response.status_code == 200
    callbacks[0].invoke.assert_called_once_with({"user_id": " U1001 "})
    callbacks[1].invoke.assert_not_called()
