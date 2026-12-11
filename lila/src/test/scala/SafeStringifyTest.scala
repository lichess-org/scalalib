package scalalib

import play.api.libs.json.*
import scalalib.json.Json.safeStringify
import scalalib.json.SafeJsonStr

class SafeStringifyTest extends munit.FunSuite:

  // Deliberately naive reference implementations, used to assert that the optimized
  // iterative serializer produces byte-for-byte identical output.
  def referenceString(s: String): String =
    s.map: c =>
      if c < ' ' || c > '~' || "<>&\"'\\`".contains(c) then f"\\u${c.toInt}%04x"
      else c.toString
    .mkString("\"", "", "\"")

  // Recursive, after:
  // https://github.com/playframework/play-json/blob/160f66a84a9c5461c52b50ac5e222534f9e05442/play-json/js/src/main/scala/StaticBinding.scala#L65
  def reference(jsValue: JsValue): String = jsValue match
    case JsNull => "null"
    case JsString(s) => referenceString(s)
    case JsNumber(n) => n.toString
    case JsFalse => "false"
    case JsTrue => "true"
    case JsArray(items) => items.map(reference).mkString("[", ",", "]")
    case JsObject(fields) =>
      fields
        .map: (k, v) =>
          s"${referenceString(k)}:${reference(v)}"
        .mkString("{", ",", "}")

  def check(js: JsValue)(using munit.Location): Unit =
    val out = safeStringify(js).value
    assertEquals(out, reference(js))
    assertEquals(Json.parse(out), js)

  test("null"):
    check(JsNull)

  test("booleans"):
    check(JsTrue)
    check(JsFalse)

  test("numbers"):
    check(JsNumber(0))
    check(JsNumber(-42))
    check(JsNumber(BigDecimal("3.14159")))
    check(JsNumber(BigDecimal("1e100")))

  test("plain strings"):
    check(JsString(""))
    check(JsString("hello world"))
    assertEquals(safeStringify(JsString("hello world")), SafeJsonStr("\"hello world\""))

  test("strings needing escaping"):
    check(JsString("quote \" backslash \\ slash /"))
    check(JsString("tab\tnewline\ncarriage\r"))
    // control chars (NUL, unit separator, DEL) built from code points so this source file
    // stays plain ASCII text rather than becoming a binary blob.
    check(JsString(s"control ${0.toChar}${31.toChar}${127.toChar} chars"))
    check(JsString("unicode ♞ é 日本語 😀"))
    assertEquals(safeStringify(JsString("a<b")), SafeJsonStr("\"a\\u003cb\""))

  test("cannot close a script element or open a comment"):
    val js = Json.obj("</script><script>" -> "</script><!-- & ' \" ` -->")
    val out = safeStringify(js).value
    assert(!out.exists("<>&'`".contains(_)), out)
    check(js)

  test("random strings"):
    val rnd = java.util.Random(42)
    val special = s"<>&\"'\\` ~${0.toChar}${31.toChar}${127.toChar}${128.toChar}é 😀${0xd800.toChar}"
    for _ <- 0 until 100_000 do
      val sb = StringBuilder()
      for _ <- 0 until rnd.nextInt(40) do
        rnd.nextInt(4) match
          case 0 => sb += special.charAt(rnd.nextInt(special.length))
          case 1 => sb += rnd.nextInt(0x10000).toChar
          case _ => sb += (32 + rnd.nextInt(95)).toChar
      val s = sb.toString
      assertEquals(safeStringify(JsString(s)).value, referenceString(s), s)

  test("empty array"):
    assertEquals(safeStringify(JsArray.empty), SafeJsonStr("[]"))
    check(JsArray.empty)

  test("empty object"):
    assertEquals(safeStringify(Json.obj()), SafeJsonStr("{}"))
    check(Json.obj())

  test("flat array"):
    check(Json.arr(1, 2, 3))
    check(Json.arr("a", "b", JsNull, true))

  test("flat object preserves key order"):
    val js = Json.obj("z" -> 1, "a" -> 2, "m" -> 3)
    assertEquals(safeStringify(js), SafeJsonStr("""{"z":1,"a":2,"m":3}"""))
    check(js)

  test("object keys needing escaping"):
    check(Json.obj("has \"quote\"" -> 1, "back\\slash" -> 2, "<tag>" -> 3))

  test("mixed nested array/object"):
    val js = Json.obj(
      "name" -> "test",
      "tags" -> Json.arr("a", "b"),
      "nested" -> Json.obj(
        "deep" -> Json.arr(Json.obj("x" -> 1), JsNull, Json.arr(2, 3))
      ),
      "flag" -> true,
      "n" -> JsNull
    )
    check(js)

  test("deep nesting via arrays does not stack overflow"):
    val depth = 100_000
    var js: JsValue = JsNumber(1)
    for _ <- 0 until depth do js = JsArray(Seq(js))
    assertEquals(safeStringify(js), SafeJsonStr("[" * depth + "1" + "]" * depth))

  test("deep nesting via single-field objects does not stack overflow"):
    val depth = 100_000
    var js: JsValue = JsNumber(1)
    for _ <- 0 until depth do js = JsObject(Seq("k" -> js))
    assertEquals(safeStringify(js), SafeJsonStr("""{"k":""" * depth + "1" + "}" * depth))
