/* Presentation only; authentication and CAPTCHA refresh remain in login.js. */
$(function () {
    $(".password-toggle").on("click", function () {
        var visible = $("#password").attr("type") === "password";
        $("#password").attr("type", visible ? "text" : "password");
        $(this).attr("aria-pressed", String(visible)).attr("aria-label", visible ? "隐藏密码" : "显示密码");
        $(this).find("i").toggleClass("fa-eye", !visible).toggleClass("fa-eye-slash", visible);
    });
    $(".captcha-refresh").on("click", function (event) {
        // Image clicks already invoke the original handler; keyboard/button clicks forward once.
        if (!$(event.target).hasClass("imgcode")) $(".imgcode").trigger("click");
    });
});
