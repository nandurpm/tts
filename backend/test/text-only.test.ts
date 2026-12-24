import test from "node:test";
import assert from "node:assert/strict";
import {prepare} from "../src/text.js";

test("ambiguous numeric compounds stay whole and literal",()=>{
  const input="1.2.3 12:30:45 2026-12 31/02/2025";
  const result=prepare(input,[],{numbers:true});
  assert.equal(result.preparedText,input);
  assert.ok(result.warnings.includes("ambiguous_number_preserved"));
  assert.ok(result.warnings.includes("time_format_preserved"));
  assert.ok(result.warnings.includes("invalid_date_preserved"));
});
test("embedded version and incomplete decimal fragments are not partly rewritten",()=>{
  const input="v1.2.3 1.2v .5";
  assert.equal(prepare(input,[],{numbers:true}).preparedText,input);
});
test("supported decimal, percent, dates, and protected URLs remain unchanged in behavior",()=>{
  const result=prepare("25% 8.5 2026-11-30 https://example.test/1.2.3",[],{numbers:true});
  assert.equal(result.preparedText,"twenty five percent eight point five thirty November two thousand twenty six https://example.test/1.2.3");
  assert.ok(result.warnings.includes("url_preserved"));
});
