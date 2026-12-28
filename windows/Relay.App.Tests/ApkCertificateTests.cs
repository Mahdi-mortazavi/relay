using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using Relay.Core;
using Xunit;

namespace Relay.App.Tests;

/// <summary>
/// The PC runs an APK's code with the shell's rights, so what counts as Relay's is
/// tested with APKs that try to pass for it. `CableTests` reads a real one.
/// </summary>
public class ApkCertificateTests
{
    private const uint V2 = 0x7109871a, V3 = 0xf05368c0, V31 = 0x1b93ad61, Padding = 0x42726577;

    private static readonly byte[] Ours = Encoding.ASCII.GetBytes("Relay's certificate");
    private static readonly byte[] Theirs = Encoding.ASCII.GetBytes("somebody else's");
    private static readonly string Sha = Convert.ToHexString(SHA256.HashData(Ours)).ToLowerInvariant();

    [Fact]
    public void RelaysOwnApkIsAccepted()
    {
        Assert.True(ApkCertificate.IsOnly(Apk((V2, [Ours]), (Padding, [])), Sha));
        Assert.True(ApkCertificate.IsOnly(Apk((V2, [Ours]), (V3, [Ours]), (V31, [Ours])), Sha));
    }

    [Fact]
    public void AnApkWithAnyOtherSignerIsNot()
    {
        Assert.False(ApkCertificate.IsOnly(Apk((V2, [Theirs])), Sha));
        // Android reads the newest block it knows, so ours in one proves nothing about the rest.
        Assert.False(ApkCertificate.IsOnly(Apk((V2, [Ours]), (V3, [Theirs])), Sha));
        Assert.False(ApkCertificate.IsOnly(Apk((V2, [Ours]), (V31, [Theirs])), Sha));
        Assert.False(ApkCertificate.IsOnly(Apk((V2, [Theirs]), (V2, [Ours])), Sha));
        Assert.False(ApkCertificate.IsOnly(Apk((V2, [Ours, Theirs])), Sha));
        Assert.False(ApkCertificate.IsOnly(Apk((V2, [])), Sha));
    }

    [Fact]
    public void WithoutAV2BlockAndroidMayHaveReadTheJarSignature()
    {
        Assert.False(ApkCertificate.IsOnly(Apk((V3, [Ours])), Sha));
        Assert.False(ApkCertificate.IsOnly(Apk((Padding, [])), Sha));
        Assert.False(ApkCertificate.IsOnly(Apk(), Sha));
    }

    [Fact]
    public void OursAsASecondCertificateOfAnotherSignerIsNotOurs()
    {
        var signer = Sized([.. Sized([.. Sized([]), .. Sized([.. Sized(Theirs), .. Sized(Ours)])])]);
        Assert.False(ApkCertificate.IsOnly(Wrap(Pair(V2, Sized(signer))), Sha));
    }

    [Fact]
    public void AFileThatIsCutOrIsNoApkIsNot()
    {
        var apk = Apk((V2, [Ours]));
        // From the end, and from the front up to where the block begins.
        for (var length = 0; length < apk.Length; length++) Assert.False(ApkCertificate.IsOnly(apk.AsSpan(0, length), Sha));
        for (var start = "file data"u8.Length + 1; start <= apk.Length; start++) Assert.False(ApkCertificate.IsOnly(apk.AsSpan(start), Sha));
        Assert.True(ApkCertificate.IsOnly(apk.AsSpan("file data"u8.Length), Sha));
        Assert.False(ApkCertificate.IsOnly([], Sha));
        Assert.False(ApkCertificate.IsOnly(new byte[4096], Sha));
        Assert.False(ApkCertificate.IsOnly(Enumerable.Repeat((byte)0xff, 4096).ToArray(), Sha));
    }

    [Fact]
    public void AZipCommentIsRefused()
    {
        var apk = Apk((V2, [Ours]));
        apk[^2] = 1;
        Assert.False(ApkCertificate.IsOnly([.. apk, 0], Sha));
    }

    [Fact]
    public void ThePinnedCertificateIsTheContracts() =>
        Assert.Equal(
            SharedContracts.Json("test-vectors.json").RootElement.GetProperty("ownHelper").GetProperty("certificateSha256").GetString(),
            ApkCertificate.Relay);

    // --- the end of an APK, as apksigner writes it ------------------------------------

    internal static byte[] Apk(params (uint Id, byte[][] Certificates)[] blocks) =>
        Wrap(blocks.SelectMany(b => Pair(b.Id, Sized(b.Certificates.SelectMany(Signer).ToArray()))).ToArray());

    private static byte[] Signer(byte[] certificate) => Sized([.. Sized([.. Sized([1, 2, 3]), .. Sized(Sized(certificate))]), .. Sized([])]);

    private static byte[] Wrap(byte[] pairs)
    {
        var size = Number64(pairs.Length + 24);
        byte[] directory = [1, 2, 3, 4, 5];
        return
        [
            .. "file data"u8, .. size, .. pairs, .. size, .. "APK Sig Block 42"u8, .. directory,
            .. "PK\x05\x06"u8, 0, 0, 0, 0, 0, 0, 0, 0, .. Number32(directory.Length), .. Number32(9), 0, 0,
        ];
    }

    private static byte[] Pair(uint id, byte[] value) => [.. Number64(value.Length + 4), .. Number32(unchecked((int)id)), .. value];

    private static byte[] Sized(byte[] part) => [.. Number32(part.Length), .. part];

    private static byte[] Number32(int n)
    {
        var b = new byte[4];
        BinaryPrimitives.WriteInt32LittleEndian(b, n);
        return b;
    }

    private static byte[] Number64(long n)
    {
        var b = new byte[8];
        BinaryPrimitives.WriteInt64LittleEndian(b, n);
        return b;
    }
}
