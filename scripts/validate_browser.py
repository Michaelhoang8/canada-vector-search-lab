"""Local project browser QA and genuine automated walkthrough recording."""

import argparse
from datetime import datetime, timezone
import os
from pathlib import Path
import subprocess
from playwright.sync_api import sync_playwright
from common import ROOT, write_json

parser = argparse.ArgumentParser()
parser.add_argument("--port", type=int, default=8841)
parser.add_argument("--capture", action="store_true")
args = parser.parse_args()
screenshots = ROOT / "runtime/screenshots"
recordings = ROOT / "runtime/recordings"
screenshots.mkdir(parents=True, exist_ok=True)
recordings.mkdir(parents=True, exist_ok=True)
checks = {}
errors = []
captures = []


def check(name, condition):
    assert condition, name
    checks[name] = True


def capture(page, name, full=False):
    if args.capture:
        page.wait_for_timeout(1200)
        path = screenshots / name
        page.screenshot(path=str(path), full_page=full)
        captures.append(path.relative_to(ROOT).as_posix())


with sync_playwright() as playwright:
    channel = os.environ.get(
        "BROWSER_CHANNEL", "msedge" if os.name == "nt" else "chromium"
    )
    browser = playwright.chromium.launch(
        channel=channel if channel != "chromium" else None, headless=True
    )
    options = {"viewport": {"width": 1440, "height": 1050}, "reduced_motion": "reduce"}
    if args.capture:
        options.update(
            record_video_dir=str(ROOT / "runtime/browser-recording"),
            record_video_size={"width": 1440, "height": 1050},
        )
    context = browser.new_context(**options)
    page = context.new_page()
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(f"http://127.0.0.1:{args.port}")
    page.wait_for_selector("#exact-results li")
    page.wait_for_selector(".rank-line", state="attached")
    check("initial_exact_results", page.locator("#exact-results li").count() == 10)
    check("initial_ann_results", page.locator("#other-results li").count() == 10)
    check("real_agreement_visible", "/10" in page.locator("#agreement").inner_text())
    check("matching_rank_connections", page.locator(".rank-line").count() > 0)
    capture(page, "comparison.png")
    page.locator("#exact-results .rank-title").first.click()
    check("source_dialog_opens", page.locator("#document-dialog").is_visible())
    check(
        "publisher_link_has_real_record",
        "open.canada.ca/data/"
        in page.locator("#document-content a").get_attribute("href"),
    )
    check(
        "truncation_explained_in_document",
        "128 tokens" in page.locator("#document-content").inner_text(),
    )
    capture(page, "source-document.png")
    page.keyboard.press("Escape")
    check("dialog_escape_closes", not page.locator("#document-dialog").is_visible())
    page.locator("#controls-toggle").click()
    check("filter_drawer_opens", page.locator("#controls").is_visible())
    page.select_option("#language", "fr")
    page.select_option("#organization", "nrcan-rncan")
    page.select_option("#candidates", "150")
    page.select_option("#visit-limit", "64")
    with page.expect_response(lambda response: response.url.endswith("/api/search")):
        page.locator("#apply").click()
    page.locator("#trace-toggle").click()
    check(
        "adaptive_fallback_visible",
        "gave up" in page.locator("#trace").inner_text(),
    )
    check(
        "french_filter_in_results",
        all(
            text == "fr"
            for text in page.locator("#other-results .lang").all_text_contents()
        ),
    )
    capture(page, "filtered-trace.png")
    page.locator("#controls-close").click()
    page.locator("#trace-toggle").click()
    page.select_option("#comparison-mode", "lexical")
    check(
        "bm25_description",
        "words that match" in page.locator("#method-description").inner_text(),
    )
    check(
        "bm25_score_not_cosine", page.locator("#other-name").inner_text() == "The old way"
    )
    capture(page, "lexical-comparison.png")
    page.locator('[data-view="trials"]').click()
    page.wait_for_selector("#trial-rows tr")
    check("sixty_visible_scenario_trials", page.locator("#trial-rows tr").count() == 60)
    check("actual_query_points", page.locator("#recall-chart circle").count() == 60)
    capture(page, "repeated-trials.png")
    page.select_option("#trial-scenario", "empty")
    check(
        "empty_recall_chart_labeled",
        "no score" in page.locator("#recall-chart").text_content(),
    )
    page.select_option("#trial-scenario", "all")
    page.locator("#trial-rows button").first.click()
    page.wait_for_selector("#compare.active")
    check(
        "trial_drills_into_query", page.locator("#query").input_value() == "energy-en"
    )
    page.locator('[data-view="history"]').click()
    page.wait_for_selector(".check-list li")
    check("actual_lifecycle_checks", page.locator(".check-list li").count() == 7)
    check(
        "fixture_history_disclosed",
        "deliberate" in page.locator("#history-content").inner_text().lower(),
    )
    capture(page, "index-history.png")
    page.locator('[data-view="source"]').click()
    check(
        "real_source_provenance",
        "36,314" in page.locator("#source-content").inner_text(),
    )
    check(
        "encoder_truncation_count",
        "5,059" in page.locator("#source-content").inner_text(),
    )
    check(
        "source_not_representative_claim",
        "not a representative sample" in page.locator("#source-content").inner_text(),
    )
    capture(page, "corpus-provenance.png", full=True)
    page.goto(f"http://127.0.0.1:{args.port}/warmer")
    page.locator("#skip").click()
    check("warmer_page_finds_it", "of 6,000" in page.locator("#count").inner_text())
    video = page.video if args.capture else None
    context.close()
    video_path = video.path() if video else None
    mobile = browser.new_context(
        viewport={"width": 390, "height": 844},
        reduced_motion="reduce",
        is_mobile=True,
        device_scale_factor=1,
    )
    small = mobile.new_page()
    small.on("pageerror", lambda error: errors.append(str(error)))
    small.goto(f"http://127.0.0.1:{args.port}")
    small.wait_for_selector("#exact-results li")
    check(
        "mobile_page_has_no_horizontal_overflow",
        small.evaluate("document.documentElement.scrollWidth <= innerWidth"),
    )
    capture(small, "mobile-comparison.png")
    small.locator("#controls-toggle").click()
    check("mobile_drawer_is_usable", small.locator("#controls").is_visible())
    small.select_option("#organization", "fixture-no-such-organization")
    with small.expect_response(lambda response: response.url.endswith("/api/search")):
        small.locator("#apply").click()
    check("mobile_drawer_closes_on_apply", not small.locator("#controls").is_visible())
    check(
        "empty_results_state",
        small.locator("#other-results li").count() == 0
        and small.locator("#agreement").inner_text() == "0",
    )
    mobile.close()
    check("no_browser_runtime_errors", not errors)
    browser.close()

if args.capture:
    output = recordings / "query-inspector-walkthrough.mp4"
    subprocess.run(
        [
            "ffmpeg",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-i",
            str(video_path),
            "-c:v",
            "libx264",
            "-crf",
            "23",
            "-pix_fmt",
            "yuv420p",
            "-movflags",
            "+faststart",
            str(output),
        ],
        check=True,
    )
write_json(
    ROOT / "reports/browser-validation.json",
    {
        "recorded_utc": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "passed": len(checks),
        "console_errors": errors,
        "screenshots": captures,
        "recording": "runtime/recordings/query-inspector-walkthrough.mp4"
        if args.capture
        else None,
    },
)
print(f"Passed {len(checks)} browser checks; captured {len(captures)} screenshots")
