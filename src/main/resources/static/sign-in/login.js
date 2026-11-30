"use strict";

const password = document.getElementById("password");
const toggle = document.getElementById("toggle-password");
toggle.hidden = false;
toggle.addEventListener("click", () => {
    const reveal = password.type === "password";
    password.type = reveal ? "text" : "password";
    toggle.setAttribute("aria-pressed", String(reveal));
    toggle.title = reveal ? "隐藏密码" : "显示密码";
});
