// The mirror's cores beside the tests, as they are beside the app on a site. And the recordings of tests/mirror/record.py, when
// $MIRROR_RECORDINGS says where they are: they take longer than a test may else.
for (const name of ["mirror_std.wasm", "mirror_card.wasm"]) {
    config.files.push({ pattern: config.basePath + "/kotlin/" + name, included: false, served: true, watched: false });
    config.proxies["/" + name] = "/base/kotlin/" + name;
}
if (process.env.MIRROR_RECORDINGS) {
    config.files.push({ pattern: process.env.MIRROR_RECORDINGS + "/*.rec", included: false, served: true, watched: false });
    config.proxies["/recordings/"] = "/absolute" + process.env.MIRROR_RECORDINGS + "/";
    config.client.mocha = { timeout: 600000 };
    config.browserNoActivityTimeout = 600000;
}
