using System.Buffers.Binary;
using System.Security.Cryptography;

namespace Relay.Core;

/// <summary>
/// Whether an APK installed on a phone is Relay's own, from the last part of the
/// file (/shared/pairing-beacon.md → "Relay's own helper"; ADR-0017).
///
/// This does not verify a signature. Android did that when it installed the APK, for
/// one of the blocks in it, and which one depends on its version. So every block has
/// to name Relay's certificate, and the v2 block has to be there: with it, Android
/// never falls back to the old JAR signature, which this does not read.
/// </summary>
public static class ApkCertificate
{
    /// <summary>SHA-256 of the certificate every Relay release is signed with.</summary>
    public const string Relay = "d551778e2287ca4f0a4c0aa1b74aec9443669c05f015bb4c5535f952a7e19f3c";

    private const uint V2 = 0x7109871a, V3 = 0xf05368c0, V31 = 0x1b93ad61;

    /// <param name="tail">The end of the file, from before its signing block.</param>
    public static bool IsOnly(ReadOnlySpan<byte> tail, string sha256)
    {
        try
        {
            // The end record, without a comment: a comment could hold a second one.
            var end = tail[^22..];
            if (Int(end) != 0x06054b50 || BinaryPrimitives.ReadUInt16LittleEndian(end[20..]) != 0) return false;

            // The signing block stands right before the zip's directory.
            var directory = tail.Length - 22 - checked((int)Int(end[12..]));
            if (!tail[(directory - 16)..directory].SequenceEqual("APK Sig Block 42"u8)) return false;
            var size = Long(tail[(directory - 24)..]);
            var pairs = tail[(directory - size)..(directory - 24)];
            if (Long(tail[(directory - size - 8)..]) != size) return false;

            var v2 = false;
            while (pairs.Length > 0)
            {
                var length = Long(pairs);
                var pair = pairs.Slice(8, length);
                pairs = pairs[(8 + length)..];
                var id = Int(pair);
                if (id is not (V2 or V3 or V31)) continue;
                if (!SignersAreAll(pair[4..], sha256)) return false;
                v2 |= id == V2;
            }
            return v2;
        }
        catch (Exception e) when (e is ArgumentException or IndexOutOfRangeException or OverflowException)
        {
            return false; // cut short, or not an APK
        }
    }

    private static bool SignersAreAll(ReadOnlySpan<byte> block, string sha256)
    {
        var signers = Take(ref block);
        if (signers.Length == 0) return false;
        while (signers.Length > 0)
        {
            var signer = Take(ref signers);
            var signedData = Take(ref signer);
            _ = Take(ref signedData); // digests
            var certificates = Take(ref signedData);
            // The first is the signer's own.
            if (Convert.ToHexString(SHA256.HashData(Take(ref certificates))) != sha256.ToUpperInvariant()) return false;
        }
        return true;
    }

    /// <summary>Reads one length-prefixed part and moves past it.</summary>
    private static ReadOnlySpan<byte> Take(ref ReadOnlySpan<byte> from)
    {
        var length = checked((int)Int(from));
        var part = from.Slice(4, length);
        from = from[(4 + length)..];
        return part;
    }

    private static uint Int(ReadOnlySpan<byte> at) => BinaryPrimitives.ReadUInt32LittleEndian(at);

    private static int Long(ReadOnlySpan<byte> at) => checked((int)BinaryPrimitives.ReadUInt64LittleEndian(at));
}
