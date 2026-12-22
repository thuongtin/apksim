package dev.apksim.health;

import android.content.pm.Signature;
import android.content.pm.SigningDetails;
import android.content.pm.SigningInfo;
import android.os.Parcel;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.DigestException;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowSigningInfo;
import org.robolectric.util.ReflectionHelpers;

/**
 * The framework's own APK verifier, which {@code getPackageArchiveInfo} runs for a file that is asked for its signers
 * (an update an app downloaded) and {@code getVerifiedSigningInfo} runs too: it checks the v2 and v3 signatures and the
 * content's digests here as on a device, given the file's bytes and a SigningInfo that answers with what it found.
 */
public final class ApkSignatures {
  private ApkSignatures() {}

  /** The framework maps the piece of the file into a java.nio.DirectByteBuffer that only ART's libcore can make; read here. */
  @Implements(className = "android.util.apk.MemoryMappedFileDataSource", isInAndroidSdk = false)
  public static class ShadowSimMemoryMappedFile {
    private FileDescriptor fd;
    private long position;
    private long size;

    @Implementation
    protected void __constructor__(FileDescriptor fd, long position, long size) {
      this.fd = fd;
      this.position = position;
      this.size = size;
    }

    @Implementation
    protected long size() {
      return size;
    }

    @Implementation
    protected void feedIntoDataDigester(
        @org.robolectric.annotation.ClassName("android.util.apk.DataDigester") Object digester, long offset, int length)
        throws IOException, DigestException {
      ByteBuffer piece = ByteBuffer.allocate(length);
      // Not closed: the descriptor is the caller's.
      FileChannel file = new FileInputStream(fd).getChannel();
      while (piece.hasRemaining()) {
        if (file.read(piece, position + offset + piece.position()) < 0) throw new IOException("The file ended early");
      }
      ReflectionHelpers.callInstanceMethod(digester, "consume",
          ReflectionHelpers.ClassParameter.from(ByteBuffer.class, piece.flip()));
    }
  }

  /** Robolectric's answers only with what a test set on the shadow, so one the framework made had no signers. */
  @Implements(value = SigningInfo.class, minSdk = 28)
  public static class ShadowSimSigningInfo extends ShadowSigningInfo {
    @RealObject private SigningInfo real;
    private boolean set;

    @Override
    public void setSignatures(Signature[] signatures) {
      set = true;
      super.setSignatures(signatures);
    }

    /** What the framework made this from, or null: made by Robolectric (a copy through a Parcel) or set by a test. */
    private SigningDetails details() {
      return set ? null : real.getSigningDetails();
    }

    @Implementation
    @Override
    protected boolean hasMultipleSigners() {
      Signature[] signers = getApkContentsSigners();
      return signers != null && signers.length > 1;
    }

    @Implementation
    @Override
    protected boolean hasPastSigningCertificates() {
      SigningDetails details = details();
      return details == null ? super.hasPastSigningCertificates() : details.hasPastSigningCertificates();
    }

    @Implementation
    @Override
    protected Signature[] getSigningCertificateHistory() {
      SigningDetails details = details();
      if (details == null) return super.getSigningCertificateHistory();
      if (hasMultipleSigners()) return null;
      return details.hasPastSigningCertificates() ? details.getPastSigningCertificates() : details.getSignatures();
    }

    @Implementation
    @Override
    protected Signature[] getApkContentsSigners() {
      SigningDetails details = details();
      return details == null ? super.getApkContentsSigners() : details.getSignatures();
    }

    @Implementation
    @Override
    public void writeToParcel(Parcel parcel, int flags) {
      SigningDetails details = details();
      if (details != null) {
        super.setSignatures(details.getSignatures());
        super.setPastSigningCertificates(details.hasPastSigningCertificates() ? details.getPastSigningCertificates() : null);
      }
      super.writeToParcel(parcel, flags);
    }
  }
}
