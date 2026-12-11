package scalalib
package json

import play.api.libs.json.{ Json as PlayJson, * }
import java.time.Instant
import cats.data.NonEmptyList
import alleycats.Zero

import scalalib.newtypes.SameRuntime
import scalalib.time.toMillis
import scalalib.newtypes.OpaqueString

// JSON string that is safe to include in HTML
opaque type SafeJsonStr = String
object SafeJsonStr extends OpaqueString[SafeJsonStr]

object Json:

  trait NoJsonHandler[A] // don't create default JSON handlers for this type

  given Zero[JsObject]:
    def zero = JsObject(Seq.empty)

  given [A, T] => (
      bts: SameRuntime[A, T],
      stb: SameRuntime[T, A],
      format: Format[A]
  ) => scala.util.NotGiven[NoJsonHandler[T]] => Format[T] =
    format.bimap(bts.apply, stb.apply)

  given [A] => (sr: SameRuntime[A, String]) => KeyWrites[A]:
    def writeKey(key: A) = sr(key)

  private val stringFormatBase: Format[String] = Format(Reads.StringReads, Writes.StringWrites)
  private val intFormatBase: Format[Int] = Format(Reads.IntReads, Writes.IntWrites)

  def stringFormat[A <: String](f: String => A): Format[A] = stringFormatBase.bimap(f, identity)
  def intFormat[A <: Int](f: Int => A): Format[A] = intFormatBase.bimap(f, identity)

  def writeAs[O, A: Writes](f: O => A) = Writes[O](o => PlayJson.toJson(f(o)))

  def writeWrap[A, B](fieldName: String)(get: A => B)(using writes: Writes[B]): OWrites[A] = OWrites: a =>
    PlayJson.obj(fieldName -> writes.writes(get(a)))

  def stringIsoWriter[O](using iso: Iso[String, O]): Writes[O] = writeAs[O, String](iso.to)
  def intIsoWriter[O](using iso: Iso[Int, O]): Writes[O] = writeAs[O, Int](iso.to)
  def anyIsoWriter[A: Writes, O](using iso: Iso[A, O]): Writes[O] = writeAs[O, A](iso.to)

  def stringIsoReader[O](using iso: Iso[String, O]): Reads[O] = Reads.of[String].map(iso.from)

  def intIsoFormat[O](using iso: Iso[Int, O]): Format[O] =
    Format[O](
      Reads.of[Int].map(iso.from),
      Writes: o =>
        JsNumber(iso to o)
    )

  def stringIsoFormat[O](using iso: Iso[String, O]): Format[O] =
    Format[O](
      Reads.of[String].map(iso.from),
      Writes: o =>
        JsString(iso to o)
    )

  def stringRead[O](from: String => O): Reads[O] = Reads.of[String].map(from)

  def optRead[O](from: String => Option[O]): Reads[O] = Reads
    .of[String]
    .flatMapResult: str =>
      from(str).fold[JsResult[O]](JsError(s"Invalid value: $str"))(JsSuccess(_))
  def optFormat[O](from: String => Option[O], to: O => String): Format[O] = Format[O](
    optRead(from),
    Writes(o => JsString(to(o)))
  )

  def tryRead[O](from: String => scala.util.Try[O]): Reads[O] = Reads
    .of[String]
    .flatMapResult: code =>
      from(code).fold(err => JsError(err.getMessage), JsSuccess(_))
  def tryFormat[O](from: String => scala.util.Try[O], to: O => String): Format[O] = Format[O](
    tryRead(from),
    Writes[O](o => JsString(to(o)))
  )

  given Writes[Instant] = writeAs(_.toMillis)

  given [A: Writes]: Writes[NonEmptyList[A]] = writeAs(_.toList)

  /** Quotes and escapes JSON to a string that is safe to embed in HTML, including <script> tags and
    * attributes.
    */
  def safeStringify(jsValue: JsValue) = SafeJsonStr:
    val sb = java.lang.StringBuilder()
    val stack = scala.collection.mutable.ArrayDeque.empty[JsValue | String]
    stack += jsValue
    while stack.nonEmpty do
      stack.removeLast() match
        case s: String => sb.append(s)
        case JsNull => sb.append("null")
        case JsString(s) => sb.append(safeJsonString(s))
        case JsNumber(n) => sb.append(n.toString)
        case JsFalse => sb.append("false")
        case JsTrue => sb.append("true")
        case JsArray(items) =>
          // Push in reverse so LIFO pops yield: [ item0 , item1 , … ]
          stack += "]"
          var rest = false
          items.reverseIterator.foreach: item =>
            if rest then stack += ","
            stack += item
            rest = true
          stack += "["
        case JsObject(fields) =>
          stack += "}"
          var rest = false
          fields.toSeq.reverseIterator.foreach: (k, v) =>
            if rest then stack += ","
            stack += v
            stack += s"${safeJsonString(k)}:"
            rest = true
          stack += "{"
    sb.toString

  private val hexDigits = "0123456789abcdef".toCharArray

  private val asciiEscape: Array[Boolean] = Array.tabulate(128): c =>
    c < ' ' || c > '~' || "<>&\"'\\`".indexOf(c) >= 0

  private inline def needsEscape(c: Char): Boolean = c > 127 || asciiEscape(c)

  private def safeJsonString(s: String): String =
    val len = s.length
    var escapes = 0
    var i = 0
    while i < len do
      if needsEscape(s.charAt(i)) then escapes += 1
      i += 1
    if escapes == 0 then s"\"$s\""
    else
      // every escape turns 1 char into 6 (\\uXXXX)
      val out = new Array[Char](len + 2 + 5 * escapes)
      out(0) = '"'
      var pos = 1
      var copyIdx = 0
      i = 0
      while i < len do
        val c = s.charAt(i)
        if needsEscape(c) then
          s.getChars(copyIdx, i, out, pos)
          pos += i - copyIdx
          out(pos) = '\\'
          out(pos + 1) = 'u'
          out(pos + 2) = hexDigits(c >>> 12)
          out(pos + 3) = hexDigits((c >>> 8) & 0xf)
          out(pos + 4) = hexDigits((c >>> 4) & 0xf)
          out(pos + 5) = hexDigits(c & 0xf)
          pos += 6
          copyIdx = i + 1
        i += 1
      s.getChars(copyIdx, len, out, pos)
      out(out.length - 1) = '"'
      String(out)
