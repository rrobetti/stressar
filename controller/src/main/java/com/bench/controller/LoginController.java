package com.bench.controller;

import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
class LoginController {
    @GetMapping(value = "/login", produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    String login(CsrfToken csrf, @RequestParam(required = false) String error,
                 @RequestParam(required = false) String logout) {
        String notice = error != null ? "<div class=\"alert alert-danger\" role=\"alert\">Invalid username or password.</div>"
                : logout != null ? "<div class=\"alert alert-success\" role=\"status\">You have signed out.</div>" : "";
        return """
                <!doctype html>
                <html lang="en"><head>
                  <meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
                  <title>Sign in - STRESSAR</title>
                  <link rel="stylesheet" href="/webjars/bootstrap/5.3.8/css/bootstrap.min.css">
                </head>
                <body class="bg-body-tertiary">
                  <header class="bg-dark text-white"><div class="container py-3 fw-bold fs-4">STRESSAR</div></header>
                  <main class="container py-5"><div class="row justify-content-center"><div class="col-sm-9 col-md-7 col-lg-5">
                    <section class="card border-0 shadow-sm"><div class="card-body p-4">
                      <h1 class="h3 mb-2">Sign in</h1>
                      <p class="text-body-secondary">Use your controller administrator credentials.</p>
                      %s
                      <form method="post" action="/login">
                        <input type="hidden" name="%s" value="%s">
                        <div class="mb-3"><label class="form-label" for="username">Username</label>
                          <input class="form-control" id="username" name="username" autocomplete="username" required autofocus></div>
                        <div class="mb-4"><label class="form-label" for="password">Password</label>
                          <input class="form-control" id="password" name="password" type="password" autocomplete="current-password" required></div>
                        <button class="btn btn-primary w-100" type="submit">Sign in</button>
                      </form>
                    </div></section>
                  </div></div></main>
                </body></html>
                """.formatted(notice, HtmlUtils.htmlEscape(csrf.getParameterName()), HtmlUtils.htmlEscape(csrf.getToken()));
    }
}
