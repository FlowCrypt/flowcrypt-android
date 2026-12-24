/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: DenBond7
 */

package com.flowcrypt.email.extensions

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import com.flowcrypt.email.R

/**
 * This class describes extension function for [FragmentActivity]
 *
 * @author Denys Bondarenko
 */

val FragmentActivity.navController: NavController
  get() = (supportFragmentManager.findFragmentById(R.id.fragmentContainerView)
      as NavHostFragment).navController

fun FragmentActivity.showFeedbackFragment() {
  showFeedbackFragment(this, navController)
}

fun FragmentActivity.showInfoDialog(
  requestKey: String,
  requestCode: Int = 0,
  dialogTitle: String? = null,
  dialogMsg: String? = null,
  buttonTitle: String? = null,
  isCancelable: Boolean = true,
  hasHtml: Boolean = false,
  useLinkify: Boolean = false,
  useWebViewToRender: Boolean = false,
  bundle: Bundle? = null
) {
  showInfoDialog(
    context = this,
    navController = navController,
    requestKey = requestKey,
    requestCode = requestCode,
    dialogTitle = dialogTitle,
    dialogMsg = dialogMsg,
    buttonTitle = buttonTitle,
    isCancelable = isCancelable,
    hasHtml = hasHtml,
    useLinkify = useLinkify,
    useWebViewToRender = useWebViewToRender,
    bundle = bundle
  )
}

fun FragmentActivity.showTwoWayDialog(
  requestCode: Int = 0,
  requestKey: String,
  dialogTitle: String? = null,
  dialogMsg: String? = null,
  positiveButtonTitle: String? = null,
  negativeButtonTitle: String? = null,
  isCancelable: Boolean = true,
  hasHtml: Boolean = false,
  useLinkify: Boolean = false
) {
  showTwoWayDialog(
    context = this,
    navController = navController,
    requestKey = requestKey,
    requestCode = requestCode,
    dialogTitle = dialogTitle,
    dialogMsg = dialogMsg,
    positiveButtonTitle = positiveButtonTitle,
    negativeButtonTitle = negativeButtonTitle,
    isCancelable = isCancelable,
    hasHtml = hasHtml,
    useLinkify = useLinkify
  )
}
