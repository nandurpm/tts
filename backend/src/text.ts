import { ApiError, object } from "./config.js";

export type Language = "ta" | "en" | "mixed";
export type Rule = { source: string; alias: string; caseSensitive: boolean; wordBoundaries: boolean };
export type PreparedText = { originalText: string; preparedText: string; language: Language; warnings: string[]; appliedRules: string[] };

const cues = /<(?:curious|excited|calm|serious|warm|documentary|explaining|amazed|thoughtful|friendly|storytelling|teacher|neutral|happy|sad|pause|inspirational)>|\[\s*(?:curious|excited|calm|serious|warm|documentary|explaining|amazed|thoughtful|friendly|storytelling|teacher|neutral|happy|sad|pause|inspirational)\s*\]/giu;
const protectedText = /(https?:\/\/[^\s<>]+|[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}|\[[^\]\n]*\]|<[^>\n]*>)/giu;
const reEscape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/gu, "\\$&");

export function language(text: string): Language {
  const ta = /\p{Script=Tamil}/u.test(text);
  return ta ? (/[a-z]/iu.test(text) ? "mixed" : "ta") : "en";
}

export function rule(value: unknown): Rule {
  const item = object(value);
  if (typeof item.source !== "string" || !item.source.trim() || item.source.length > 120 ||
      typeof item.alias !== "string" || !item.alias.trim() || item.alias.length > 200) throw new ApiError(422, "alias_required");
  return {source: item.source.trim().normalize("NFC"), alias: item.alias.trim().normalize("NFC"),
    caseSensitive: item.caseSensitive === true, wordBoundaries: item.wordBoundaries !== false};
}

const english = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ");
const tamil = "பூஜ்ஜியம் ஒன்று இரண்டு மூன்று நான்கு ஐந்து ஆறு ஏழு எட்டு ஒன்பது பத்து பதினொன்று பன்னிரண்டு பதின்மூன்று பதினான்கு பதினைந்து பதினாறு பதினேழு பதினெட்டு பத்தொன்பது".split(" ");
const enTens = "  twenty thirty forty fifty sixty seventy eighty ninety".split(" ");
const taTens = "  இருபது முப்பது நாற்பது ஐம்பது அறுபது எழுபது எண்பது தொண்ணூறு".split(" ");
const taJoins = "  இருபத்து முப்பத்து நாற்பத்து ஐம்பத்து அறுபத்து எழுபத்து எண்பத்து தொண்ணூற்று".split(" ");
const taHundreds = " நூறு இருநூறு முந்நூறு நானூறு ஐந்நூறு அறுநூறு எழுநூறு எண்ணூறு தொள்ளாயிரம்".split(" ");

function integer(n: number, ta: boolean): string {
  if (n < 20) return (ta ? tamil : english)[n]!;
  if (n < 100) {
    const rest = n % 10;
    return (ta ? (rest ? taJoins : taTens) : enTens)[Math.floor(n / 10)]! + (rest ? " " + integer(rest, ta) : "");
  }
  if (n < 1000) {
    const index = Math.floor(n / 100);
    const rest = n % 100;
    const base = ta ? taHundreds[index]! : integer(index, false) + " hundred";
    const head = ta && rest ? (index === 9 ? "தொள்ளாயிரத்து" : base.slice(0, -1) + "்று") : base;
    return head + (rest ? " " + integer(rest, ta) : "");
  }
  const scale = n >= 10000000 ? 10000000 : n >= 100000 ? 100000 : 1000;
  const count = Math.floor(n / scale), rest = n % scale;
  if (!ta) return integer(count, false) + (scale === 10000000 ? " crore" : scale === 100000 ? " lakh" : " thousand") +
      (rest ? " " + integer(rest, false) : "");
  const suffix = scale === 10000000 ? (rest ? "கோடியே" : "கோடி")
    : scale === 100000 ? (rest ? "லட்சத்து" : "லட்சம்") : (rest ? "ஆயிரத்து" : "ஆயிரம்");
  return (count === 1 && scale === 1000 ? "" : integer(count, true) + " ") + suffix + (rest ? " " + integer(rest, true) : "");
}

const monthEn = "January February March April May June July August September October November December".split(" ");
const monthTa = "ஜனவரி பிப்ரவரி மார்ச் ஏப்ரல் மே ஜூன் ஜூலை ஆகஸ்ட் செப்டம்பர் அக்டோபர் நவம்பர் டிசம்பர்".split(" ");
// Match a complete numeric token rather than rewriting a prefix of a timestamp,
// version, address, or malformed date. Unsupported compound tokens stay literal.
const numbers = /(?<![\p{L}\p{N}_.]|\d[:/-])(?:\d+(?::\d+)+|\d+(?:[-/]\d+)+|(?:₹\s*)?-?\d+(?:,\d+)*(?:\.\d+)*%?)(?![\p{L}\p{N}_]|[.:/-]\d)/gu;

function expand(token: string, ta: boolean, warnings: Set<string>) {
  const value = token.trim();
  if (value.includes(":")) { warnings.add("time_format_preserved"); return token; }
  if (/^\d+(?:[-/]\d+)+$/u.test(value)) {
    if (!/^(?:\d{4}-\d{1,2}-\d{1,2}|\d{1,2}\/\d{1,2}\/\d{4})$/u.test(value)) { warnings.add("ambiguous_number_preserved"); return token; }
    const [first, month, last] = value.split(/[-/]/u).map(Number);
    const y = value.includes("/") ? last! : first!, d = value.includes("/") ? first! : last!, m = month!;
    const date = new Date(Date.UTC(y, m - 1, d));
    if (date.getUTCFullYear() !== y || date.getUTCMonth() + 1 !== m || date.getUTCDate() !== d) {
      warnings.add("invalid_date_preserved"); return token;
    }
    return `${integer(d, ta)} ${(ta ? monthTa : monthEn)[m - 1]} ${integer(y, ta)}`;
  }
  if ((value.match(/\./gu)?.length ?? 0) > 1) { warnings.add("ambiguous_number_preserved"); return token; }
  if (value.includes(",") && !/^[₹\s-]*(?:\d{1,3}(?:,\d{3})+|\d{1,2}(?:,\d{2})*,\d{3})(?:\.\d+)?%?$/u.test(value)) {
    warnings.add("ambiguous_number_preserved"); return token;
  }
  const [whole, fraction] = value.replace(/[,₹%\s-]/gu, "").split(".");
  const digits = (s: string) => [...s].map(ch => (ta ? tamil : english)[Number(ch)]).join(" ");
  const spoken = whole!.length > 8 || /^0\d/u.test(whole!) ? digits(whole!) : integer(Number(whole), ta);
  return (token.startsWith(" ") ? " " : "") + (value.includes("-") ? (ta ? "மைனஸ் " : "minus ") : "") + spoken +
    (fraction ? (ta ? " புள்ளி " : " point ") + digits(fraction) : "") +
    (value.includes("₹") ? (ta ? " ரூபாய்" : " rupees") : value.endsWith("%") ? (ta ? " சதவீதம்" : " percent") : "");
}

export function prepare(text: string, rules: Rule[] = [], options: {numbers?: boolean; numberLanguage?: "ta" | "en"; language?: Language} = {}): PreparedText {
  const warnings = new Set<string>(), applied = new Set<string>();
  const detected = options.language ?? language(text);
  const ta = (options.numberLanguage ?? detected) !== "en";
  const patterns = [...rules].sort((a, b) => b.source.length - a.source.length).map(item => ({
    item, match: new RegExp((item.wordBoundaries ? "(?<![\\p{L}\\p{M}\\p{N}])" : "") + reEscape(item.source) +
      (item.wordBoundaries ? "(?![\\p{L}\\p{M}\\p{N}])" : ""), item.caseSensitive ? "gu" : "giu"),
  }));
  const convert = (s: string) => options.numbers ? s
    .replace(/[௦-௯]/gu, char => String(char.charCodeAt(0) - 0x0be6))
    .replace(numbers, token => expand(token, ta, warnings)) : s;
  const preparedText = text.normalize("NFC").replace(/\r\n?/gu, "\n").replace(cues, "").split(protectedText).map((part, index) => {
    if (index % 2) {
      if (/^https?:/iu.test(part)) warnings.add("url_preserved");
      else if (part.includes("@") && !/^[<\[]/u.test(part)) warnings.add("email_preserved");
      return part;
    }
    const found = patterns.flatMap(({item, match}) =>
      [...part.matchAll(match)].map(m => ({ start: m.index, end: m.index + m[0].length, item })))
      .sort((a, b) => a.start - b.start || b.end - a.end);
    let result = "", cursor = 0;
    for (const match of found) {
      if (match.start < cursor) continue;
      result += convert(part.slice(cursor, match.start)) + match.item.alias;
      cursor = match.end;
      applied.add(match.item.source);
    }
    return result + convert(part.slice(cursor));
  }).join("").replace(/[\p{Zs}\t]+/gu, " ").replace(/ *\n */gu, "\n")
    .replace(/\n{3,}/gu, "\n\n").replace(/[，！？]/gu, ch => ({"，":",","！":"!","？":"?"})[ch]!).trim();
  return { originalText: text, preparedText, language: detected, warnings: [...warnings], appliedRules: [...applied] };
}
