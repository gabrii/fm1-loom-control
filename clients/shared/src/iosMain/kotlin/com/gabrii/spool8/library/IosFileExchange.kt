@file:OptIn(ExperimentalForeignApi::class)

package com.gabrii.spool8.library

import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.popoverPresentationController
import platform.UniformTypeIdentifiers.UTTypeData
import platform.darwin.NSObject

/** The iPhone's share sheet, which has Save to Files in it, and its file chooser, over whatever the app shows. */
internal class IosFileExchange : FileExchange {
    override suspend fun give(name: String, bytes: ByteArray): Boolean {
        val folder = NSTemporaryDirectory() + "given"
        val path = "$folder/${safeFileName(name)}"
        withContext(Dispatchers.IO) {
            try {
                // (the one before stayed for the app that it was given to, which may read it late)
                NSFileManager.defaultManager.removeItemAtPath(folder, null)
                makeFolder(folder)
                writeFile(path, bytes)
            } catch (e: FileError) {
                throw e.told(::cannotSave)
            }
        }
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { waiting ->
                val sheet = UIActivityViewController(listOf(NSURL.fileURLWithPath(path)), null)
                // (told again when another one is chosen after it)
                sheet.completionWithItemsHandler = { _, isDone, _, _ -> if (waiting.isActive) waiting.resume(isDone) }
                val over = frontController()
                // An iPad wants to know where it comes from: the middle, with no arrow
                sheet.popoverPresentationController?.apply {
                    sourceView = over.view
                    sourceRect = over.view.bounds.useContents { CGRectMake(size.width / 2, size.height / 2, 0.0, 0.0) }
                    permittedArrowDirections = 0u
                }
                over.presentViewController(sheet, true, null)
            }
        }
    }

    override suspend fun take(): TakenFile? {
        val url = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<NSURL?> { waiting ->
                // (as a copy of the app's own: it can be read after the chooser is gone)
                val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeData), asCopy = true)
                picker.delegate = Chosen(waiting).also { chosen = it }
                frontController().presentViewController(picker, true, null)
            }
        } ?: return null
        val path = url.path ?: throw cannotTake()
        return withContext(Dispatchers.IO) {
            try {
                TakenFile(url.lastPathComponent.orEmpty(), readFile(path, MOST_TAKEN) ?: throw cannotTake())
            } catch (e: FileError) {
                throw cannotTake(e)
            } finally {
                NSFileManager.defaultManager.removeItemAtPath(path, null)
            }
        }
    }

    /** Kept here for as long as the chooser is open: the chooser itself doesn't. */
    private var chosen: Chosen? = null

    private class Chosen(private val waiting: CancellableContinuation<NSURL?>) : NSObject(), UIDocumentPickerDelegateProtocol {
        override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) =
            answer(didPickDocumentsAtURLs.firstOrNull() as? NSURL)

        override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = answer(null)

        private fun answer(url: NSURL?) {
            if (waiting.isActive) waiting.resume(url)
        }
    }

    private fun frontController(): UIViewController {
        val windows = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
            .flatMap { it.windows.filterIsInstance<UIWindow>() }
        var front = (windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull())?.rootViewController
            ?: throw LibraryException("SPOOL-8 has to be on the screen for this.")
        while (true) front = front.presentedViewController ?: return front
    }
}
