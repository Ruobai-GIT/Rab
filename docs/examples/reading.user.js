// ==UserScript==
// @name 阅读行高
// @namespace Rab.examples
// @version 1.0
// @match https://example.com/*
// @grant GM_addStyle
// @run-at document-idle
// ==/UserScript==
GM_addStyle('article p, main p { line-height: 1.8 !important; }');
